package com.sableos.core.checkpoint;

/**
 * 一次工具调用的动作状态（057 FR-003）。
 *
 * @param toolCallId 模型给出的调用标识（020 配对键）
 * @param toolName 工具名
 * @param sideEffect 副作用类别（决定恢复时是否需要核对现场）
 * @param outcome 结果确认度（{@link ToolActionOutcome#CONFIRMED} 的调用恢复时不重放）
 */
public record ToolActionState(
    String toolCallId,
    String toolName,
    ToolActionSideEffect sideEffect,
    ToolActionOutcome outcome) {

  public ToolActionState {
    sideEffect = sideEffect == null ? ToolActionSideEffect.UNKNOWN : sideEffect;
    outcome = outcome == null ? ToolActionOutcome.UNKNOWN : outcome;
  }

  /** 是否需要现场核对：有副作用的调用在结果未知时必须核对。 */
  public boolean needsVerification() {
    return sideEffect != ToolActionSideEffect.NONE && outcome == ToolActionOutcome.UNKNOWN;
  }
}
