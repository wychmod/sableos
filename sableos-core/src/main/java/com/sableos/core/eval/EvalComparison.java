package com.sableos.core.eval;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 两次评测之间的对照结果（059 FR-014 / FR-015）。
 *
 * <p>逐题差异与汇总差异分开：`regressed` / `newlyPassed` 回答「哪道题变了」， `currentSummary` / `baselineSummary`
 * 回答「整体如何」。两者都保留——只看总数会掩盖退步。
 *
 * @param comparable 两份报告是否可比（题库版本与模型相同）
 * @param incomparabilityReasons 不可比原因（可比时为空）
 * @param newlyPassed 本次通过、基准未通过或未执行的题目
 * @param regressed 本次未通过或未执行、基准通过的题目（退步点名）
 * @param notExecuted 本次或基准任一侧为 {@code SKIPPED} 的题目（未执行）
 * @param stillFailing 两版都未通过的题目（保留全部失败记录）
 * @param currentSummary 本次汇总
 * @param baselineSummary 基准汇总
 * @param notes 对照级提示（不可比时的说明、题库版本差异等）
 */
public record EvalComparison(
    boolean comparable,
    List<String> incomparabilityReasons,
    List<String> newlyPassed,
    List<String> regressed,
    List<String> notExecuted,
    List<String> stillFailing,
    EvalReportSummary currentSummary,
    EvalReportSummary baselineSummary,
    List<String> notes) {

  public EvalComparison {
    // 内联 List.copyOf：SpotBugs 经 helper 间接调用无法识别不可变包装（EI_EXPOSE_REP），勿改回抽方法。
    incomparabilityReasons =
        incomparabilityReasons == null ? List.of() : List.copyOf(incomparabilityReasons);
    newlyPassed = newlyPassed == null ? List.of() : List.copyOf(newlyPassed);
    regressed = regressed == null ? List.of() : List.copyOf(regressed);
    notExecuted = notExecuted == null ? List.of() : List.copyOf(notExecuted);
    stillFailing = stillFailing == null ? List.of() : List.copyOf(stillFailing);
    notes = notes == null ? List.of() : List.copyOf(notes);
  }

  /** 是否出现退步（总通过率上升时也必须单独为真）。 */
  public boolean hasRegression() {
    return !regressed.isEmpty();
  }

  /** 通过率差（本次 − 基准）；任一侧分母为 0 时为 null。 */
  public Double passRateDelta() {
    if (currentSummary == null || baselineSummary == null) {
      return null;
    }
    Double current = currentSummary.passRate();
    Double baseline = baselineSummary.passRate();
    if (current == null || baseline == null) {
      return null;
    }
    return current - baseline;
  }

  /** 人类可读的一行摘要。 */
  public String summaryLine() {
    String rate = currentSummary == null ? "n/a" : currentSummary.passRateText();
    return "通过率 "
        + rate
        + "；新增通过 "
        + newlyPassed.size()
        + "，退步 "
        + regressed.size()
        + "，未执行 "
        + notExecuted.size()
        + "，仍失败 "
        + stillFailing.size();
  }

  /** 空的比较结果（没有基准时的占位）。 */
  public static EvalComparison none(EvalReportSummary current) {
    return new EvalComparison(
        true, List.of(), List.of(), List.of(), List.of(), List.of(), current, null, List.of());
  }

  /** 参与对照的题号全集（按当前报告顺序，再补基准独有的题）。 */
  public Set<String> comparedIds() {
    Set<String> ids = new LinkedHashSet<>();
    ids.addAll(newlyPassed);
    ids.addAll(regressed);
    ids.addAll(notExecuted);
    ids.addAll(stillFailing);
    return ids;
  }
}
