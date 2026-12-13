package com.sableos.core.eval;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 059 SC-004：总通过率上升也必须点名退步的具体题目。 */
class EvalComparisonTest {

  private static final Instant NOW = Instant.parse("2026-12-13T00:00:00Z");

  @Test
  @DisplayName("SC-004：总通过率上升但某题由通过变失败，regressed 必须点名")
  void regressionNamedEvenWhenPassRateRises() {
    // 基准：3 题 1 过 2 不过（33.3%）；本次：3 题 2 过 1 不过（66.7%），但 boot-main-class 退步。
    EvalReport baseline =
        report(
            "suite-001@1",
            "m1",
            result("boot-main-class", EvalStatus.PASSED),
            result("missing-file", EvalStatus.FAILED),
            result("survey-only", EvalStatus.FAILED));
    EvalReport current =
        report(
            "suite-001@1",
            "m1",
            result("boot-main-class", EvalStatus.FAILED),
            result("missing-file", EvalStatus.PASSED),
            result("survey-only", EvalStatus.PASSED));

    EvalComparison comparison = EvalComparator.compare(baseline, current);

    assertThat(comparison.comparable()).isTrue();
    assertThat(comparison.regressed()).containsExactly("boot-main-class");
    assertThat(comparison.newlyPassed()).containsExactlyInAnyOrder("missing-file", "survey-only");
    assertThat(comparison.currentSummary().passRate())
        .isGreaterThan(comparison.baselineSummary().passRate());
  }

  @Test
  @DisplayName("PASSED → ERROR 也算退步（环境故障不能被忽略）")
  void passedToErrorCountsAsRegression() {
    EvalReport baseline = report("suite-001@1", "m1", result("q", EvalStatus.PASSED));
    EvalReport current = report("suite-001@1", "m1", result("q", EvalStatus.ERROR));

    assertThat(EvalComparator.compare(baseline, current).regressed()).containsExactly("q");
  }

  @Test
  @DisplayName("任一侧 SKIPPED 归入未执行")
  void skippedGoesToNotExecuted() {
    EvalReport baseline = report("suite-001@1", "m1", result("a", EvalStatus.PASSED));
    EvalReport current =
        report(
            "suite-001@1", "m1", result("a", EvalStatus.SKIPPED), result("b", EvalStatus.SKIPPED));

    EvalComparison comparison = EvalComparator.compare(baseline, current);

    assertThat(comparison.notExecuted()).containsExactlyInAnyOrder("a", "b");
    assertThat(comparison.regressed()).isEmpty();
  }

  @Test
  @DisplayName("两版都未通过的题保留在 stillFailing")
  void stillFailingKept() {
    EvalReport baseline = report("suite-001@1", "m1", result("a", EvalStatus.FAILED));
    EvalReport current = report("suite-001@1", "m1", result("a", EvalStatus.FAILED));

    assertThat(EvalComparator.compare(baseline, current).stillFailing()).containsExactly("a");
  }

  @Test
  @DisplayName("题库版本不同 → comparable=false 并给出原因，但仍列出差异")
  void differentSuiteVersionIsNotComparable() {
    EvalReport baseline = report("suite-001@1", "m1", result("a", EvalStatus.FAILED));
    EvalReport current = report("suite-001@2", "m1", result("a", EvalStatus.PASSED));

    EvalComparison comparison = EvalComparator.compare(baseline, current);

    assertThat(comparison.comparable()).isFalse();
    assertThat(comparison.incomparabilityReasons()).anyMatch(r -> r.contains("题库版本"));
    assertThat(comparison.newlyPassed()).containsExactly("a");
  }

  @Test
  @DisplayName("模型不同 → comparable=false")
  void differentModelIsNotComparable() {
    EvalReport baseline = report("suite-001@1", "m1", result("a", EvalStatus.PASSED));
    EvalReport current = report("suite-001@1", "m2", result("a", EvalStatus.PASSED));

    EvalComparison comparison = EvalComparator.compare(baseline, current);

    assertThat(comparison.comparable()).isFalse();
    assertThat(comparison.incomparabilityReasons()).anyMatch(r -> r.contains("模型"));
  }

  @Test
  @DisplayName("没有基准时返回空对照")
  void noBaselineYieldsNone() {
    EvalReport current = report("suite-001@1", "m1", result("a", EvalStatus.PASSED));

    EvalComparison comparison = EvalComparator.compare(null, current);

    assertThat(comparison.baselineSummary()).isNull();
    assertThat(comparison.regressed()).isEmpty();
    assertThat(comparison.currentSummary().passed()).isEqualTo(1);
  }

  private static EvalReport report(
      String suiteVersion, String model, EvalQuestionResult... results) {
    return EvalReport.of(
        suiteVersion,
        NOW,
        NOW.plusSeconds(5),
        new EvalEnvironment("p", model, "pf", "tf", "agent"),
        List.of(results),
        List.of());
  }

  private static EvalQuestionResult result(String id, EvalStatus status) {
    return new EvalQuestionResult(
        id, id, "", "", status, List.of(), null, null, null, null, 0, 0, 0, 1L, List.of(),
        List.of());
  }
}
