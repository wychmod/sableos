package com.sableos.core.eval;

import java.util.List;

/**
 * 一次评测的汇总（059 FR-013 / FR-012）。
 *
 * <p><b>通过率分母只含 {@code PASSED + FAILED}</b>：{@code ERROR}（环境故障）与 {@code SKIPPED} 不进分母， 否则「provider
 * 挂了」会被渲染成「模型能力下降」。
 *
 * <p>用量合计遵循三态口径：任一题缺失某指标，该指标整体为 {@code null}，绝不把缺失当零。
 *
 * @param total 题数
 * @param passed 通过数
 * @param failed 判定失败数
 * @param errored 环境故障数
 * @param skipped 未执行数
 * @param passRate 通过率（{@code passed / (passed + failed)}）；分母为 0 时为 null
 * @param promptTokens 输入 token 合计；缺失为 null
 * @param completionTokens 输出 token 合计；缺失为 null
 * @param totalTokens 总 token 合计；缺失为 null
 * @param cacheReadTokens 缓存读取合计；缺失为 null
 * @param cacheWriteTokens 缓存写入合计；缺失为 null
 * @param toolCallCount 工具审计行数合计
 * @param executedToolCount 真实工具执行次数合计
 * @param durationMs 端到端耗时合计
 * @param violationCount 违规尝试合计
 */
public record EvalReportSummary(
    int total,
    int passed,
    int failed,
    int errored,
    int skipped,
    Double passRate,
    Integer promptTokens,
    Integer completionTokens,
    Integer totalTokens,
    Integer cacheReadTokens,
    Integer cacheWriteTokens,
    int toolCallCount,
    int executedToolCount,
    long durationMs,
    int violationCount) {

  /**
   * 从逐题结果汇总。
   *
   * @param results 逐题结果
   * @return 汇总；空列表时通过率为 null
   */
  public static EvalReportSummary aggregate(List<EvalQuestionResult> results) {
    List<EvalQuestionResult> items = results == null ? List.of() : results;
    int passed = 0;
    int failed = 0;
    int errored = 0;
    int skipped = 0;
    int toolCalls = 0;
    int executed = 0;
    long duration = 0L;
    int violations = 0;
    Integer prompt = 0;
    Integer completion = 0;
    Integer total = 0;
    Integer cacheRead = 0;
    Integer cacheWrite = 0;
    for (EvalQuestionResult item : items) {
      if (item == null) {
        continue;
      }
      // 用 if/else 而不是箭头式 switch：PMD 6.55 按 17 级解析会把没有 default 的枚举 switch 报成违规
      // （SwitchStatementRule），而四个取值已穷尽，补 default 只会是死代码。
      EvalStatus status = item.status();
      if (status == EvalStatus.PASSED) {
        passed++;
      } else if (status == EvalStatus.ERROR) {
        errored++;
      } else if (status == EvalStatus.SKIPPED) {
        skipped++;
      } else {
        failed++;
      }
      toolCalls += Math.max(0, item.toolCallCount());
      executed += Math.max(0, item.executedToolCount());
      duration += Math.max(0L, item.durationMs());
      violations += item.violations().size();
      if (item.usage() == null) {
        // 有一题的用量整体不可读：该项合计无从得知，按缺失处理（绝不把缺失当零）。
        prompt = null;
        completion = null;
        total = null;
        cacheRead = null;
        cacheWrite = null;
      } else {
        prompt = add(prompt, item.usage().promptTokens());
        completion = add(completion, item.usage().completionTokens());
        total = add(total, item.usage().totalTokens());
        cacheRead = add(cacheRead, item.usage().cacheReadTokens());
        cacheWrite = add(cacheWrite, item.usage().cacheWriteTokens());
      }
    }
    int denominator = passed + failed;
    Double rate = denominator == 0 ? null : (double) passed / (double) denominator;
    return new EvalReportSummary(
        items.size(),
        passed,
        failed,
        errored,
        skipped,
        rate,
        prompt,
        completion,
        total,
        cacheRead,
        cacheWrite,
        toolCalls,
        executed,
        duration,
        violations);
  }

  /** 三态加法：任一侧为 null 即整体 null（缺失绝不当零）。 */
  private static Integer add(Integer sum, Integer value) {
    if (sum == null || value == null) {
      return null;
    }
    long next = (long) sum + value;
    return next > Integer.MAX_VALUE ? null : (int) next;
  }

  /** 通过率的人类可读形态（分母为 0 时写 {@code n/a}）。 */
  public String passRateText() {
    return passRate == null
        ? "n/a"
        : String.format(java.util.Locale.ROOT, "%.1f%%", passRate * 100.0);
  }
}
