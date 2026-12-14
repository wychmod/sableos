package com.sableos.core.checkpoint;

import com.sableos.core.filechange.TaskWorkspace;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.security.ToolAuditArgumentMinimizer;
import com.sableos.core.session.MessageRole;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionMessage;
import com.sableos.core.task.SessionTodoItem;
import com.sableos.core.task.SessionTodoStore;
import com.sableos.core.tool.ToolExecutionAttributes;
import com.sableos.core.tool.ToolResult;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * 把「当前这次运行走到哪了」采集成可持久化的 {@link CheckpointPayload}（057 FR-002、FR-004）。
 *
 * <p><b>脱敏在这里一次性完成，下游不再有机会泄漏原文</b>：原任务只留长度 + SHA-256 + 短预览；待处理调用的参数走 {@link
 * ToolAuditArgumentMinimizer}（048 的唯一最小化口径）；已确认结果走 {@link
 * SensitiveDataSanitizer#summarizeToolResult} 的摘要；任何字段都不接收入参原文。
 *
 * <p>本类无状态、不持锁、不做 IO（待办与工作区由调用方在抓取上下文后传入），因此可以在虚拟线程里安全调用。
 */
public final class RunCheckpointCollector {

  /** 原任务预览的字符上限：只够人认出「这是哪一次任务」，不足以还原内容。 */
  static final int TASK_PREVIEW_CHARS = 32;

  private final SensitiveDataSanitizer sanitizer;
  private final ToolAuditArgumentMinimizer minimizer;

  public RunCheckpointCollector(SensitiveDataSanitizer sanitizer) {
    this.sanitizer = sanitizer == null ? new SensitiveDataSanitizer(List.of()) : sanitizer;
    this.minimizer = new ToolAuditArgumentMinimizer(this.sanitizer);
  }

  /**
   * 采集一份快照载荷。
   *
   * @param session 当前会话快照（历史已经包含本轮已回填的工具结果）
   * @param todos 当前会话待办（调用方从 {@link SessionTodoStore#get(String)} 取；null 视为空）
   * @param pending 尚未拿到结果的调用（调用方按工具边界的真实状态构造）
   * @param confirmed 已确认结果的调用（调用方按工具边界的真实状态构造）
   * @param actions 全部工具调用的动作状态（完整、不裁剪）
   * @param remainingActiveBudgetMs 剩余活跃预算（毫秒）
   * @param workspace 025 活动任务工作区（可空）
   * @param approval 审批前的绑定摘要（可空）
   * @return 已脱敏的载荷
   */
  public CheckpointPayload collect(
      Session session,
      List<SessionTodoItem> todos,
      List<CheckpointPayload.PendingToolCall> pending,
      List<CheckpointPayload.ConfirmedResult> confirmed,
      List<ToolActionState> actions,
      long remainingActiveBudgetMs,
      TaskWorkspace workspace,
      CheckpointPayload.ApprovalBindingSummary approval) {
    return collect(
        session,
        todos,
        pending,
        confirmed,
        actions,
        remainingActiveBudgetMs,
        workspace,
        approval,
        null,
        null);
  }

  /**
   * 采集一份快照载荷，并记录 058 的配置指纹。
   *
   * @param configFingerprint 当前 Agent 与模型配置的规范化指纹；null 表示本次装配无从得知（读取侧按「未记录」处理）
   * @return 已脱敏的载荷
   */
  public CheckpointPayload collect(
      Session session,
      List<SessionTodoItem> todos,
      List<CheckpointPayload.PendingToolCall> pending,
      List<CheckpointPayload.ConfirmedResult> confirmed,
      List<ToolActionState> actions,
      long remainingActiveBudgetMs,
      TaskWorkspace workspace,
      CheckpointPayload.ApprovalBindingSummary approval,
      String configFingerprint) {
    return collect(
        session,
        todos,
        pending,
        confirmed,
        actions,
        remainingActiveBudgetMs,
        workspace,
        approval,
        configFingerprint,
        null);
  }

  /**
   * 采集一份快照载荷，并记录 058 的配置指纹与运行授权。
   *
   * @param toolGrant 原运行实际生效的授权；null 表示本次装配无从得知（旧快照 / 轻量单测）
   * @return 已脱敏的载荷
   */
  public CheckpointPayload collect(
      Session session,
      List<SessionTodoItem> todos,
      List<CheckpointPayload.PendingToolCall> pending,
      List<CheckpointPayload.ConfirmedResult> confirmed,
      List<ToolActionState> actions,
      long remainingActiveBudgetMs,
      TaskWorkspace workspace,
      CheckpointPayload.ApprovalBindingSummary approval,
      String configFingerprint,
      com.sableos.core.tool.ToolGrant toolGrant) {
    List<SessionMessage> messages = session == null ? List.of() : session.messages();
    List<CheckpointPayload.ConfirmedResult> trimmed = trimConfirmed(confirmed);
    boolean truncated = confirmed != null && trimmed.size() < confirmed.size();
    SessionHistoryCodec.Encoded history =
        SessionHistoryCodec.encodeTail(messages, CheckpointPayload.MAX_MESSAGES_BYTES, sanitizer);
    return new CheckpointPayload(
        CheckpointPayload.CURRENT_SCHEMA_VERSION,
        originalTask(messages),
        messages.size(),
        messages.isEmpty() ? -1 : messages.size() - 1,
        history.json(),
        history.truncated(),
        toTodos(todos),
        pending == null ? List.of() : pending,
        trimmed,
        actions == null ? List.of() : actions,
        remainingActiveBudgetMs,
        workspace == null ? null : workspace.workspaceId(),
        approval,
        truncated,
        configFingerprint,
        toolGrant);
  }

  /**
   * 从会话历史里取「原任务」——最后一条 USER 消息，且只留脱敏摘要。
   *
   * <p>取最后一条而不是第一条：恢复后继续发生的对话会追加 USER 消息，最后一条才是「本次续跑面对的任务」。找不到 USER 消息时返回 null，
   * 由调用方决定是否仍写快照（不编造一个空任务）。
   *
   * @param messages 会话历史
   * @return 原任务摘要或 null
   */
  public CheckpointPayload.OriginalTask originalTask(List<SessionMessage> messages) {
    if (messages == null) {
      return null;
    }
    for (int i = messages.size() - 1; i >= 0; i--) {
      SessionMessage message = messages.get(i);
      if (message != null && message.role() == MessageRole.USER) {
        return summarizeTask(message.content());
      }
    }
    return null;
  }

  /**
   * 原任务的脱敏摘要：长度 + 规范化 SHA-256 + 前缀预览。
   *
   * @param content 用户消息原文（不落库）
   * @return 摘要；{:code null} 或空串时返回 null
   */
  public CheckpointPayload.OriginalTask summarizeTask(String content) {
    if (content == null || content.isEmpty()) {
      return null;
    }
    String preview = sanitizer.sanitize(content).text();
    preview = SensitiveDataSanitizer.truncate(preview, TASK_PREVIEW_CHARS);
    return new CheckpointPayload.OriginalTask(content.length(), sha256(content), preview);
  }

  /**
   * 若给定工具存在「已确认且无需核对」的调用，返回其 {@code toolCallId} 集合——供恢复前的重放拦截使用。
   *
   * @param latest 最新快照（可空）
   * @return 已确认调用标识集合（不可变）
   */
  public static java.util.Set<String> confirmedCallIds(RunCheckpoint latest) {
    if (latest == null) {
      return java.util.Set.of();
    }
    CheckpointPayload payload = CheckpointPayloadCodec.decode(latest.payloadJson());
    if (payload == null) {
      return java.util.Set.of();
    }
    java.util.Set<String> ids = new java.util.LinkedHashSet<>();
    for (ToolActionState action : payload.toolActions()) {
      if (action.outcome() == ToolActionOutcome.CONFIRMED) {
        ids.add(action.toolCallId());
      }
    }
    return java.util.Collections.unmodifiableSet(ids);
  }

  private List<CheckpointPayload.ConfirmedResult> trimConfirmed(
      List<CheckpointPayload.ConfirmedResult> confirmed) {
    if (confirmed == null || confirmed.size() <= CheckpointPayload.MAX_CONFIRMED_RESULTS) {
      return confirmed == null ? List.of() : List.copyOf(confirmed);
    }
    return List.copyOf(
        confirmed.subList(
            confirmed.size() - CheckpointPayload.MAX_CONFIRMED_RESULTS, confirmed.size()));
  }

  private static List<CheckpointPayload.TodoSnapshot> toTodos(List<SessionTodoItem> todos) {
    if (todos == null || todos.isEmpty()) {
      return List.of();
    }
    List<CheckpointPayload.TodoSnapshot> rows = new ArrayList<>(todos.size());
    for (SessionTodoItem item : todos) {
      if (item == null) {
        continue;
      }
      rows.add(
          new CheckpointPayload.TodoSnapshot(item.content(), item.status(), item.activeForm()));
    }
    return List.copyOf(rows);
  }

  /**
   * 构造一次「待执行」调用的摘要（PRE_TOOL 写入用）。
   *
   * @param toolCallId 调用标识
   * @param toolName 工具名
   * @param argumentsJson 模型给出的原始参数（本方法内部最小化，调用方不要自行脱敏）
   * @return 最小化后的待执行调用
   */
  public CheckpointPayload.PendingToolCall pendingCall(
      String toolCallId, String toolName, String argumentsJson) {
    return new CheckpointPayload.PendingToolCall(
        toolCallId, toolName, minimizer.minimize(toolName, argumentsJson));
  }

  /**
   * 构造一次「已确认结果」的摘要（POST_TOOL_RESULT 写入用）。
   *
   * <p>{@code success} 为 {@code true} 与 {@code false}
   * 都是<b>确定结论</b>：恢复时都不重放。工具失败同样不该被重跑——重跑会让「可能已生效」 变成 「确定生效两次」。
   *
   * @param toolCallId 调用标识
   * @param toolName 工具名
   * @param result 工具结果
   * @return 已脱敏结果摘要
   */
  public CheckpointPayload.ConfirmedResult confirmedResult(
      String toolCallId, String toolName, ToolResult result) {
    SensitiveDataSanitizer.ToolResultSummary summary =
        sanitizer.summarizeToolResult(toolName, result);
    return new CheckpointPayload.ConfirmedResult(
        toolCallId, toolName, result != null && result.success(), summary.summary());
  }

  /**
   * 构造一次工具调用的动作状态。
   *
   * @param toolCallId 调用标识
   * @param toolName 工具名
   * @param attributes 工具执行属性（决定副作用类别）；null 按 {@link ToolActionSideEffect#UNKNOWN}
   * @param outcome 结果确认度
   * @return 动作状态
   */
  public static ToolActionState toolAction(
      String toolCallId,
      String toolName,
      ToolExecutionAttributes attributes,
      ToolActionOutcome outcome) {
    return new ToolActionState(
        toolCallId, toolName, ToolActionSideEffect.of(toolName, attributes), outcome);
  }

  /**
   * 规范化 SHA-256（UTF-8 字节）。
   *
   * @param value 原文
   * @return 64 位小写十六进制
   */
  public static String sha256(String value) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException impossible) {
      // JDK 21 必须提供 SHA-256；到这里说明运行时被破坏了，不是可恢复的业务错误。
      throw new IllegalStateException("SHA-256 不可用", impossible);
    }
  }
}
