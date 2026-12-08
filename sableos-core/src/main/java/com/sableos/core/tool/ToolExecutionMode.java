package com.sableos.core.tool;

/**
 * 工具调用的执行方式（落 {@code tool_invocations.execution_mode} 列）。
 *
 * <p><b>035 口径收紧</b>：{@link #REAL} 现在<b>只</b>表示「真正进入了 {@link SableTool#execute}」。在此之前，工具不存在、入参
 * 解析失败、人工答复回填等「解析到调用但未执行」的分支也写 {@code REAL}，导致按 {@code REAL} 统计实际执行次数必然偏高。这些分支 改落 {@link
 * #NOT_EXECUTED}，于是「{@code execution_mode = REAL} ⇔ 真实执行过一次工具」成为可依赖的判据。
 *
 * <p>历史行不会回填：本规格之前落库的「工具不存在 / 入参非法」审计仍写着 {@code REAL}，按 {@code REAL} 聚合时会被算作一次执行， 这是已知且已记录的口径偏差。
 */
public enum ToolExecutionMode {

  /** 真正调用了 {@code SableTool.execute}（执行前校验全部通过）；{@code success} 表示工具本身成败。 */
  REAL,

  /**
   * 解析到了一次工具调用，但没有进入 {@code execute()}：工具不存在、入参 JSON 非法、人工答复回填、试跑测试投递、文件回退审计。
   *
   * <p>这些行仍是有效审计（成败与原因照常记录），只是不计入「工具实际执行次数」。
   */
  NOT_EXECUTED,

  /** 试跑（030）下的模拟：未产生任何真实副作用。 */
  SIMULATED,

  /** 试跑（030）下的跳过：未产生任何真实副作用。 */
  SKIPPED,

  /** 执行前被拒绝（授权、Hook、取消/超时、审批拒绝、无人值守、试跑拒绝），{@code execute()} 零调用。 */
  DENIED
}
