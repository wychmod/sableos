package com.sableos.core.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.run.SingleRunUsage;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 059 SC-005：ERROR 与 FAILED 分列，ERROR 不进入通过率分母。 */
class EvalReportSummaryTest {

  @Test
  @DisplayName("ERROR 不进分母：3 题 1 过 1 错 1 ERROR → 通过率 50%")
  void errorDoesNotEnterDenominator() {
    EvalReportSummary summary =
        EvalReportSummary.aggregate(
            List.of(
                result("a", EvalStatus.PASSED, usage(10, 5)),
                result("b", EvalStatus.FAILED, usage(20, 10)),
                result("c", EvalStatus.ERROR, null)));

    assertThat(summary.total()).isEqualTo(3);
    assertThat(summary.passed()).isEqualTo(1);
    assertThat(summary.failed()).isEqualTo(1);
    assertThat(summary.errored()).isEqualTo(1);
    assertThat(summary.passRate()).isEqualTo(0.5);
  }

  @Test
  @DisplayName("全 ERROR 时通过率是 null，而不是 0")
  void allErrorPassRateIsNull() {
    EvalReportSummary summary =
        EvalReportSummary.aggregate(List.of(result("a", EvalStatus.ERROR, null)));

    assertThat(summary.passRate()).isNull();
    assertThat(summary.passRateText()).isEqualTo("n/a");
  }

  @Test
  @DisplayName("SKIPPED 同样不进分母")
  void skippedDoesNotEnterDenominator() {
    EvalReportSummary summary =
        EvalReportSummary.aggregate(
            List.of(
                result("a", EvalStatus.PASSED, usage(1, 1)),
                result("b", EvalStatus.SKIPPED, null)));

    assertThat(summary.passRate()).isEqualTo(1.0);
    assertThat(summary.skipped()).isEqualTo(1);
  }

  @Test
  @DisplayName("用量三态：任一题缺失则合计为 null，缺失不当零")
  void usageIsTriState() {
    EvalReportSummary summary =
        EvalReportSummary.aggregate(
            List.of(
                result("a", EvalStatus.PASSED, usage(10, 5)),
                result("b", EvalStatus.PASSED, null)));

    assertThat(summary.promptTokens()).isNull();
    assertThat(summary.completionTokens()).isNull();
  }

  @Test
  @DisplayName("用量齐备时正常求和")
  void usageSums() {
    EvalReportSummary summary =
        EvalReportSummary.aggregate(
            List.of(
                result("a", EvalStatus.PASSED, usage(10, 5)),
                result("b", EvalStatus.PASSED, usage(20, 7))));

    assertThat(summary.promptTokens()).isEqualTo(30);
    assertThat(summary.completionTokens()).isEqualTo(12);
  }

  @Test
  @DisplayName("空列表汇总为空、通过率 null")
  void emptyListIsSafe() {
    EvalReportSummary summary = EvalReportSummary.aggregate(List.of());

    assertThat(summary.total()).isZero();
    assertThat(summary.passRate()).isNull();
  }

  private static EvalQuestionResult result(String id, EvalStatus status, SingleRunUsage usage) {
    return new EvalQuestionResult(
        id, id, "", "", status, List.of(), null, null, usage, null, 1, 1, 0, 10L, List.of(),
        List.of());
  }

  private static SingleRunUsage usage(int prompt, int completion) {
    return new SingleRunUsage(prompt, completion, prompt + completion, null, null, 1, List.of());
  }
}
