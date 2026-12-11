package com.sableos.web.api.dto;

import com.sableos.core.prompt.ContextDiagnostics;
import java.util.List;

/**
 * 上下文取舍诊断的对外视图（047）。
 *
 * <p>只投影编号、估算与原因；<b>不含</b>工具原文或提示词正文，因此可以安全外发。
 *
 * @param runId 运行 ID
 * @param sessionId 会话标识
 * @param enabled 诊断收集开关当前是否打开（关闭时 {@code turns} 恒为空）
 * @param turns 按请求顺序排列的逐请求诊断
 */
public record ContextDiagnosticsView(
    String runId, String sessionId, boolean enabled, List<Turn> turns) {

  public ContextDiagnosticsView {
    turns = turns == null ? List.of() : List.copyOf(turns);
  }

  /** 从 core 的暂存快照投影。 */
  public static ContextDiagnosticsView from(
      com.sableos.core.prompt.ContextDiagnosticsStore.RunContext snapshot, boolean enabled) {
    return new ContextDiagnosticsView(
        snapshot.runId(),
        snapshot.sessionId(),
        enabled,
        snapshot.turns().stream().map(ContextDiagnosticsView::from).toList());
  }

  private static Turn from(ContextDiagnostics diagnostics) {
    return new Turn(
        diagnostics.requestSeq(),
        diagnostics.turn(),
        diagnostics.providerName(),
        diagnostics.modelName(),
        diagnostics.modelWindowTokens(),
        diagnostics.reservedOutputTokens(),
        diagnostics.availableInputTokens(),
        diagnostics.totalEstimatedInputTokens(),
        diagnostics.summaryCoveredUntilIndex(),
        diagnostics.decisions().stream().map(ContextDiagnosticsView::from).toList());
  }

  private static Decision from(ContextDiagnostics.ContextDecision decision) {
    return new Decision(
        decision.kind().name(),
        decision.reason().name(),
        decision.startIndex(),
        decision.endIndex(),
        decision.estimatedTokens(),
        decision.toolName(),
        decision.toolCallId(),
        decision.refId());
  }

  /**
   * 单次模型请求的诊断。
   *
   * @param requestSeq 本次运行内的请求序号（1 起；定位单次请求的权威标识）
   * @param turn 采集时的 {@code RunContext.turn()}（旁证，可能落后一轮）
   * @param providerName provider 名
   * @param modelName 模型名
   * @param modelWindowTokens 模型窗口
   * @param reservedOutputTokens 预留输出
   * @param availableInputTokens 可用输入上限
   * @param totalEstimatedInputTokens 本次输入估算
   * @param summaryCoveredUntilIndex 生效摘要的覆盖上界（无摘要为 0）
   * @param decisions 逐条取舍原因
   */
  public record Turn(
      int requestSeq,
      int turn,
      String providerName,
      String modelName,
      int modelWindowTokens,
      int reservedOutputTokens,
      int availableInputTokens,
      int totalEstimatedInputTokens,
      int summaryCoveredUntilIndex,
      List<Decision> decisions) {

    public Turn {
      decisions = decisions == null ? List.of() : List.copyOf(decisions);
    }
  }

  /**
   * 单条取舍原因。
   *
   * @param kind {@code TOOL_RESULT_REFERENCED} / {@code HISTORY_UNIT_SKIPPED}
   * @param reason {@code OVER_BUDGET} / {@code BUDGET_INSUFFICIENT} / {@code SUMMARY_COVERED} /
   *     {@code SUMMARY_NOT_INJECTED}
   * @param startIndex 起始消息下标（含）
   * @param endIndex 结束消息下标（不含）
   * @param estimatedTokens 涉及内容的估算 token
   * @param toolName 工具名（仅工具结果引用）
   * @param toolCallId 工具调用 ID（仅工具结果引用）
   * @param refId 引用 ID（仅工具结果引用；可用它回查原始记录）
   */
  public record Decision(
      String kind,
      String reason,
      int startIndex,
      int endIndex,
      int estimatedTokens,
      String toolName,
      String toolCallId,
      String refId) {}
}
