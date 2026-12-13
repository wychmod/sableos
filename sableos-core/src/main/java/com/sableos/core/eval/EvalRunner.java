package com.sableos.core.eval;

/**
 * 评测执行端口（059）。CLI 只依赖本接口；实现在 core（{@link DefaultEvalRunner}），Spring 装配在 boot。
 *
 * <p>实现必须保证：题库解析失败抛 {@link EvalSuiteException}（快速失败点名），执行期的环境故障落 {@code ERROR}
 * 而不是抛出——调用方拿到的一定是完整报告。
 */
public interface EvalRunner {

  /**
   * 执行一次评测。
   *
   * @param plan 执行计划（题库、Agent、并发度、样本解析根）
   * @return 完整报告（逐题结果 + 汇总）；单题环境故障不会让本方法抛出
   * @throws EvalSuiteException 题库本身不可用（此时尚未开始执行，零运行、零审计）
   */
  EvalReport run(EvalRunPlan plan);
}
