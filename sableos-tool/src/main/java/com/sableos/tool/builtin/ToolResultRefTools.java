package com.sableos.tool.builtin;

import com.sableos.core.prompt.ToolResultRefContent;
import com.sableos.core.prompt.ToolResultRefStatus;
import com.sableos.core.prompt.ToolResultRefStore;
import com.sableos.core.tool.SideEffectClass;
import com.sableos.core.tool.ToolAttributes;
import com.sableos.core.trace.TraceContext;
import com.sableos.tool.ToolFailureException;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Optional;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * 受控工具结果回查（{@code read_tool_result}，019 Phase 1）。
 *
 * <p>当工具结果被上下文预算压缩成受控片段后，模型可凭片段里的 {@code ref_id} 分页读取原文。**会话硬锁定**：本工具只从 {@link
 * TraceContext#business(String)} 读取当前运行会话 ID，不接受调用方传入 {@code sessionId}；跨会话引用一律拒绝。
 *
 * <p>本工具不访问文件系统、Shell 或网络，只经 {@link ToolResultRefStore} 读当前会话已生成的记录，因此没有 {@code Sandbox} 目标（与
 * {@code TodoTools} / {@code InteractionTools} 同口径，须在 {@code ToolSandboxWiringTest.EXEMPTIONS}
 * 登记理由）。审计仍由 {@code ToolExecutor} 落 {@code tool_invocations}。
 */
public class ToolResultRefTools {

  /** 缺省单次读取字符数。 */
  static final int DEFAULT_MAX_CHARS = 4_000;

  /** 单次读取硬上限：防止一次 {@code read_tool_result} 又把上下文撑爆。 */
  static final int MAX_CHARS_LIMIT = 16_000;

  private final ToolResultRefStore refStore;

  /**
   * @param refStore 引用回查端口；本类只持有协作者引用，不返回它
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：ToolResultRefStore 是注入的协作者引用，本类不暴露它、也不返回其内部集合；"
              + "共享同一份存储正是按会话隔离读取的设计。撤销条件：新增暴露该字段的 getter。")
  public ToolResultRefTools(ToolResultRefStore refStore) {
    this.refStore = refStore;
  }

  @Tool(name = "read_tool_result", description = "按引用标识分页读取当前会话中被预算压缩的大工具结果原文；仅限当前会话，禁止跨会话读取")
  @ToolAttributes(
      readOnly = true,
      parallelizable = true,
      sideEffectClass = SideEffectClass.READ_ONLY)
  public String readToolResult(
      @ToolParam(description = "上下文中给出的工具结果引用 ID，如 tref_xxx") String refId,
      @ToolParam(required = false, description = "起始字符偏移量，默认 0") Integer offsetChars,
      @ToolParam(required = false, description = "本次最多读取字符数，默认 4000，上限 16000") Integer maxChars) {
    String sessionId = currentSessionId();
    String sanitizedRefId = sanitize(refId);
    if (sanitizedRefId.isBlank()) {
      throw new ToolFailureException("refId 不能为空", false);
    }
    int offset = offsetChars == null ? 0 : Math.max(0, offsetChars);
    int limit =
        maxChars == null ? DEFAULT_MAX_CHARS : Math.max(1, Math.min(maxChars, MAX_CHARS_LIMIT));
    Optional<ToolResultRefContent> content =
        refStore.readContent(sessionId, sanitizedRefId, offset, limit);
    if (content.isEmpty()) {
      // 未命中（含引用属于其他会话）：不扩大读取范围，也不泄露跨会话存在性。
      throw new ToolFailureException("当前会话无权访问或不存在工具结果引用：" + sanitizedRefId, false);
    }
    ToolResultRefContent found = content.get();
    ToolResultRefStatus status = found.effectiveStatus();
    if (status == ToolResultRefStatus.EXPIRED || status == ToolResultRefStatus.UNAVAILABLE) {
      return "[tool_result_ref="
          + sanitizedRefId
          + " 状态="
          + status.name()
          + "] 原因："
          + (found.unavailableReason() == null ? "不可用" : found.unavailableReason());
    }
    return render(sanitizedRefId, found);
  }

  private static String render(String refId, ToolResultRefContent content) {
    StringBuilder out = new StringBuilder();
    out.append("[refId=")
        .append(refId)
        .append(" offset=")
        .append(content.offsetChars())
        .append(" returned=")
        .append(content.returnedChars())
        .append('/')
        .append(content.totalChars())
        .append(" hasMore=")
        .append(content.hasMore())
        .append(" status=")
        .append(content.effectiveStatus().name())
        .append("]\n");
    out.append(content.content() == null ? "" : content.content());
    return out.toString();
  }

  /** 会话标识取自 {@link TraceContext}（{@code AgentService} 在跑循环前写入）；缺失时直接失败，不读任何引用。 */
  private static String currentSessionId() {
    String sessionId = TraceContext.business(TraceContext.MDC_SESSION_ID);
    if (sessionId == null || sessionId.isBlank()) {
      throw new ToolFailureException("当前上下文缺少会话标识，无法读取工具结果引用", false);
    }
    return sessionId;
  }

  /** 入参进入失败消息前的 CRLF 净化（保持 replaceAll 字面形态，findsecbugs 只认这种写法）。 */
  private static String sanitize(String value) {
    return value == null ? "" : value.replaceAll("[\r\n]", "_").trim();
  }
}
