package com.sableos.core.checkpoint;

import java.util.List;

/**
 * 运行快照的正文（057 FR-002、FR-004）。
 *
 * <p><b>脱敏是数据形状本身保证的，不靠写入时的自觉</b>：原任务只留长度、SHA-256 与前缀预览，消息只留条数与末条索引，工具参数由 {@link
 * com.sableos.core.security.ToolAuditArgumentMinimizer} 最小化，工具结果由 {@link
 * com.sableos.core.security.SensitiveDataSanitizer} 摘要。任何字段都不承载「原文」这一概念。
 *
 * <p>{@code schemaVersion} 让读取侧能在字段演进时明确拒绝而不是猜；{@code truncated} 标记 {@code confirmedResults} 是否因
 * 体积上限被裁剪（{@code toolActions} 永不裁剪——恢复安全依赖它完整）。
 *
 * @param schemaVersion 载荷结构版本
 * @param originalTask 原任务摘要（可为 null：任务来源不是用户消息时）
 * @param messageCount 快照时刻的会话消息条数
 * @param lastMessageIndex 最后一条消息的下标（消息数为 0 时为 -1）
 * @param messagesJson 会话历史的尾部副本（{@code List<SessionMessage>} 的 JSON）
 * @param messagesTruncated {@code messagesJson} 是否因体积上限被截掉了更早的消息
 * @param todos 会话待办快照（与 024 的三字段一致）
 * @param pendingToolCalls 尚未拿到结果的工具调用
 * @param confirmedResults 已确认结果的调用与摘要
 * @param toolActions 全部工具调用的动作状态（完整、不裁剪）
 * @param remainingActiveBudgetMs 快照时刻的剩余活跃预算（毫秒）
 * @param workspaceId 025 活动任务工作区标识（可空）
 * @param approvalBinding 审批前中断时的绑定摘要（可空）
 * @param truncated {@code confirmedResults} 是否被裁剪
 * @param configFingerprint 058：快照时刻 Agent 与模型配置的规范化指纹（可空——旧快照没有这一列）
 * @param toolGrant 058：原运行实际生效的工具授权快照（可空——旧快照没有这一列，按「无从比较」处理）
 */
@edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
    value = "EI_EXPOSE_REP",
    justification =
        "确认误报：四个列表字段在紧凑构造器里都过 List.copyOf / EMPTY → List.of()，返回的是不可变视图，"
            + "调用方改不动内部状态。撤销条件：任一处改成直接存参数或返回可变集合。")
public record CheckpointPayload(
    int schemaVersion,
    OriginalTask originalTask,
    int messageCount,
    int lastMessageIndex,
    String messagesJson,
    boolean messagesTruncated,
    List<TodoSnapshot> todos,
    List<PendingToolCall> pendingToolCalls,
    List<ConfirmedResult> confirmedResults,
    List<ToolActionState> toolActions,
    long remainingActiveBudgetMs,
    String workspaceId,
    ApprovalBindingSummary approvalBinding,
    boolean truncated,
    String configFingerprint,
    com.sableos.core.tool.ToolGrant toolGrant) {

  /** 当前载荷结构版本（058 追加 {@code toolGrant}）。 */
  public static final int CURRENT_SCHEMA_VERSION = 3;

  /** {@code confirmedResults} 的条数上限：超出时只保留最近若干条并置 {@code truncated=true}。 */
  public static final int MAX_CONFIRMED_RESULTS = 20;

  /**
   * 会话历史尾部副本的字节上限。
   *
   * <p>运行期的会话历史只由 {@code AgentService} 在整段 {@code process} 结束时落库，因此进程在运行中途消失时，存储里的 {@code
   * messages_json} <b>不含</b>本轮已回填的工具结果。快照必须自带一份历史尾部，恢复才有依据——否则「文件已改、结果已确认」的事实 只能从审计里重新拼，而模型看不到。
   *
   * <p>取尾部而不是全部：恢复只需要「最近这一段」来延续上下文，更早的历史即便丢掉也不影响正确性（只是模型少了些背景）。
   */
  public static final int MAX_MESSAGES_BYTES = 256 * 1024;

  public CheckpointPayload {
    todos = (todos == null) ? List.of() : List.copyOf(todos);
    pendingToolCalls = (pendingToolCalls == null) ? List.of() : List.copyOf(pendingToolCalls);
    confirmedResults = (confirmedResults == null) ? List.of() : List.copyOf(confirmedResults);
    toolActions = (toolActions == null) ? List.of() : List.copyOf(toolActions);
    remainingActiveBudgetMs = Math.max(0L, remainingActiveBudgetMs);
  }

  /**
   * 058 之前的 15 参形态（无运行授权快照）。
   *
   * <p>旧快照没有授权列：恢复侧按「无从比较」处理，执行期只能回落到当前 Profile 的声明集合； 新快照必须带上原运行实际生效的授权，避免委派子运行的窄授权被悄悄放宽。
   */
  public CheckpointPayload(
      int schemaVersion,
      OriginalTask originalTask,
      int messageCount,
      int lastMessageIndex,
      String messagesJson,
      boolean messagesTruncated,
      List<TodoSnapshot> todos,
      List<PendingToolCall> pendingToolCalls,
      List<ConfirmedResult> confirmedResults,
      List<ToolActionState> toolActions,
      long remainingActiveBudgetMs,
      String workspaceId,
      ApprovalBindingSummary approvalBinding,
      boolean truncated,
      String configFingerprint) {
    this(
        schemaVersion,
        originalTask,
        messageCount,
        lastMessageIndex,
        messagesJson,
        messagesTruncated,
        todos,
        pendingToolCalls,
        confirmedResults,
        toolActions,
        remainingActiveBudgetMs,
        workspaceId,
        approvalBinding,
        truncated,
        configFingerprint,
        null);
  }

  /**
   * 058 之前的 14 参形态（无配置指纹）。
   *
   * <p>保留它让既有构造点与测试夹具零改动：指纹为 null 表示「快照没有记录过配置」，核对侧按「无从比较」处理而不是判为变化。
   */
  public CheckpointPayload(
      int schemaVersion,
      OriginalTask originalTask,
      int messageCount,
      int lastMessageIndex,
      String messagesJson,
      boolean messagesTruncated,
      List<TodoSnapshot> todos,
      List<PendingToolCall> pendingToolCalls,
      List<ConfirmedResult> confirmedResults,
      List<ToolActionState> toolActions,
      long remainingActiveBudgetMs,
      String workspaceId,
      ApprovalBindingSummary approvalBinding,
      boolean truncated) {
    this(
        schemaVersion,
        originalTask,
        messageCount,
        lastMessageIndex,
        messagesJson,
        messagesTruncated,
        todos,
        pendingToolCalls,
        confirmedResults,
        toolActions,
        remainingActiveBudgetMs,
        workspaceId,
        approvalBinding,
        truncated,
        null,
        null);
  }

  /**
   * 原任务摘要：绝不承载原文。
   *
   * @param length 原文长度（字符数）
   * @param sha256 原文的规范化 SHA-256（64 位小写十六进制）
   * @param preview 经脱敏的前缀预览（最多 32 字符）
   */
  public record OriginalTask(int length, String sha256, String preview) {}

  /**
   * 会话待办快照（与 024 {@code SessionTodoItem} 三字段一致）。
   *
   * @param content 任务描述
   * @param status {@code pending} / {@code in_progress} / {@code completed}
   * @param activeForm 进行中时的展示文案（可空）
   */
  public record TodoSnapshot(String content, String status, String activeForm) {}

  /**
   * 尚未拿到结果的工具调用。
   *
   * @param toolCallId 调用标识
   * @param toolName 工具名
   * @param argumentsSummary 已最小化的参数摘要（048 口径）
   */
  public record PendingToolCall(String toolCallId, String toolName, String argumentsSummary) {}

  /**
   * 已确认结果的调用。
   *
   * @param toolCallId 调用标识
   * @param toolName 工具名
   * @param success 工具是否成功
   * @param resultSummary 已脱敏的结果摘要（≤ 200 字符）
   */
  public record ConfirmedResult(
      String toolCallId, String toolName, boolean success, String resultSummary) {}

  /**
   * 审批前中断时的绑定摘要（057 FR-002）。只带「核对一个审批要看到什么」的最小集合，不带载荷原文。
   *
   * @param interactionId 022 审批请求标识
   * @param logicalTarget 展示用目标
   * @param targetVersion 目标版本绑定串
   * @param paramsSummary 已脱敏的参数摘要
   */
  public record ApprovalBindingSummary(
      String interactionId, String logicalTarget, String targetVersion, String paramsSummary) {}

  /** 需要现场核对的调用（有副作用且结果未知）。 */
  public List<ToolActionState> callsNeedingVerification() {
    return toolActions.stream().filter(ToolActionState::needsVerification).toList();
  }
}
