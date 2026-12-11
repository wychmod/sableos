package com.sableos.core.prompt;

import java.util.List;

/**
 * 一次模型请求的上下文取舍诊断（047，契约 §2）。
 *
 * <p>在既有 {@link BudgetBreakdown} 的<b>汇总</b>之上补 <b>逐条原因</b>：哪条工具结果被换成了引用、哪个历史单元被整组跳过、
 * 跳过的原因是预算不足还是已被会话摘要覆盖。按 {@code runId} + 模型轮次（{@code turn}）定位。
 *
 * <p><b>不复制正文</b>：本记录只放编号（消息下标 / 单元范围）、工具调用 ID、引用 ID、估算 token 与原因，
 * 绝不包含工具结果原文、提示词正文或会话内容——诊断可以放心外发与长期留在内存里。
 *
 * @param runId 018 运行 ID（无运行上下文时为 null）
 * @param sessionId 会话标识
 * @param requestSeq 本次运行内的请求序号（1 起，由 {@link ContextDiagnosticsStore} 在记录时分配；未入存储时为 0）。
 *     <b>这是定位请求的权威标识</b>——{@code RunContext.turn()} 在 ReAct 循环里于模型调用之后才推进，直接拿它会错一轮。
 * @param turn 采集时的 {@code RunContext.turn()}（无运行上下文为 0，仅作旁证）
 * @param providerName 本次请求用的 provider 名
 * @param modelName 本次请求用的模型名
 * @param modelWindowTokens 模型窗口 W
 * @param reservedOutputTokens 预留输出 R
 * @param availableInputTokens 可用输入上限 {@code W - R}
 * @param totalEstimatedInputTokens 本次渲染后的输入估算
 * @param summaryCoveredUntilIndex 本次生效摘要的覆盖上界（无摘要为 0）
 * @param decisions 逐条取舍原因（按消息下标升序稳定排序）
 */
public record ContextDiagnostics(
    String runId,
    String sessionId,
    int requestSeq,
    int turn,
    String providerName,
    String modelName,
    int modelWindowTokens,
    int reservedOutputTokens,
    int availableInputTokens,
    int totalEstimatedInputTokens,
    int summaryCoveredUntilIndex,
    List<ContextDecision> decisions) {

  public ContextDiagnostics {
    decisions = decisions == null ? List.of() : List.copyOf(decisions);
  }

  /** 带请求序号的副本（存储层记录时分配）。 */
  public ContextDiagnostics withRequestSeq(int seq) {
    return new ContextDiagnostics(
        runId,
        sessionId,
        seq,
        turn,
        providerName,
        modelName,
        modelWindowTokens,
        reservedOutputTokens,
        availableInputTokens,
        totalEstimatedInputTokens,
        summaryCoveredUntilIndex,
        decisions);
  }

  /** 某一种取舍。 */
  public enum Kind {
    /** 工具结果超预算，改为受控引用（{@code toolCallId} / {@code refId} 可直接回查原始记录）。 */
    TOOL_RESULT_REFERENCED,
    /** 一个完整历史单元没有进入本次上下文。 */
    HISTORY_UNIT_SKIPPED
  }

  /** 取舍原因。 */
  public enum Reason {
    /** 单条工具结果超过单结果预算，替换为受控片段 + 引用。 */
    OVER_BUDGET,
    /** 该历史单元装不下剩余预算，整组跳过（继续尝试更早的单元）。 */
    BUDGET_INSUFFICIENT,
    /** 该历史单元已被当前生效的会话摘要覆盖，不再重复注入。 */
    SUMMARY_COVERED,
    /**
     * 该历史单元本该被 ACTIVE 摘要覆盖，但摘要段本轮装不下预算、没有注入（049 P-1）。
     *
     * <p>与 {@link #SUMMARY_COVERED} 的区别：后者是「内容已经进了摘要段」，本条是「内容<b>没</b>进摘要、
     * 要靠历史路径补，但历史预算也不够」。既然两边都没注入，这条单元就必须显式报出来，否则就是静默丢段。
     */
    SUMMARY_NOT_INJECTED
  }

  /**
   * 单条取舍原因。
   *
   * @param kind 取舍类型
   * @param reason 原因
   * @param startIndex 起始消息下标（含）；历史单元取单元首条
   * @param endIndex 结束消息下标（不含）；工具结果引用为 {@code startIndex + 1}
   * @param estimatedTokens 涉及内容的估算 token（工具结果为原文估算，历史单元为单元渲染估算）
   * @param toolName 工具名（仅工具结果引用）
   * @param toolCallId 工具调用 ID（仅工具结果引用；旧会话可能为 null）
   * @param refId 引用 ID（仅工具结果引用；落库失败退化为纯内存片段时为草案 ID）
   */
  public record ContextDecision(
      Kind kind,
      Reason reason,
      int startIndex,
      int endIndex,
      int estimatedTokens,
      String toolName,
      String toolCallId,
      String refId) {

    /** 工具结果被引用替换。 */
    public static ContextDecision referenced(
        int messageIndex, int estimatedTokens, String toolName, String toolCallId, String refId) {
      return new ContextDecision(
          Kind.TOOL_RESULT_REFERENCED,
          Reason.OVER_BUDGET,
          messageIndex,
          messageIndex + 1,
          estimatedTokens,
          toolName,
          toolCallId,
          refId);
    }

    /** 历史单元被整组跳过。 */
    public static ContextDecision skipped(HistoryUnit unit, int estimatedTokens, Reason reason) {
      return new ContextDecision(
          Kind.HISTORY_UNIT_SKIPPED,
          reason,
          unit.startIndex(),
          unit.endIndex(),
          estimatedTokens,
          null,
          null,
          null);
    }
  }
}
