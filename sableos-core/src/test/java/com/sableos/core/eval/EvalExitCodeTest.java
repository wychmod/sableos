package com.sableos.core.eval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 059 FR-018：退出码自成一套，FAILED 优先于 ERROR。 */
class EvalExitCodeTest {

  @Test
  @DisplayName("全过返回 0")
  void allPassedIsZero() {
    assertThat(EvalExitCode.from(List.of(result(EvalStatus.PASSED))).code()).isZero();
  }

  @Test
  @DisplayName("有 FAILED 返回 1")
  void failedIsOne() {
    assertThat(
            EvalExitCode.from(List.of(result(EvalStatus.PASSED), result(EvalStatus.FAILED))).code())
        .isEqualTo(1);
  }

  @Test
  @DisplayName("只有 ERROR 返回 2")
  void errorIsTwo() {
    assertThat(
            EvalExitCode.from(List.of(result(EvalStatus.PASSED), result(EvalStatus.ERROR))).code())
        .isEqualTo(2);
  }

  @Test
  @DisplayName("FAILED 与 ERROR 同时存在时优先返回 1")
  void failedTakesPriorityOverError() {
    assertThat(
            EvalExitCode.from(List.of(result(EvalStatus.ERROR), result(EvalStatus.FAILED))).code())
        .isEqualTo(1);
  }

  @Test
  @DisplayName("SKIPPED 不影响退出码")
  void skippedDoesNotAffectCode() {
    assertThat(
            EvalExitCode.from(List.of(result(EvalStatus.PASSED), result(EvalStatus.SKIPPED)))
                .code())
        .isZero();
  }

  @Test
  @DisplayName("空列表与 null 视为全过（没有失败判定）")
  void emptyIsAllPassed() {
    assertThat(EvalExitCode.from(List.of()).code()).isZero();
    assertThat(EvalExitCode.from((List<EvalQuestionResult>) null).code()).isZero();
  }

  @Test
  @DisplayName("参数错误是 3，与 sableos run 的输入错误 2 不同")
  void inputErrorIsThree() {
    assertThat(EvalExitCode.INPUT_ERROR.code()).isEqualTo(3);
    assertThat(EvalExitCode.HAS_ERROR.code()).isEqualTo(2);
  }

  private static EvalQuestionResult result(EvalStatus status) {
    return new EvalQuestionResult(
        "q", "q", "", "", status, List.of(), null, null, null, null, 0, 0, 0, 1L, List.of(),
        List.of());
  }
}
