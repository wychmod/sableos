package com.sableos.core.run;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class SingleRunOutcomeTest {

  @Test
  @DisplayName("035 自然收尾映射为 COMPLETED，轮数上限 / 连续失败映射为 PARTIAL")
  void completedStatusDerivesFromStopReason() {
    assertThat(SingleRunOutcome.from(RunStatus.COMPLETED, "COMPLETED"))
        .isEqualTo(SingleRunOutcome.COMPLETED);
    assertThat(SingleRunOutcome.from(RunStatus.COMPLETED, "MAX_ITERATIONS"))
        .isEqualTo(SingleRunOutcome.PARTIAL);
    assertThat(SingleRunOutcome.from(RunStatus.COMPLETED, "REPEATED_FAILURE"))
        .isEqualTo(SingleRunOutcome.PARTIAL);
  }

  @Test
  @DisplayName("COMPLETED 状态缺 terminalReason 时按自然收尾，不误判为 PARTIAL")
  void completedWithoutReasonIsNatural() {
    assertThat(SingleRunOutcome.from(RunStatus.COMPLETED, null))
        .isEqualTo(SingleRunOutcome.COMPLETED);
    assertThat(SingleRunOutcome.from(RunStatus.COMPLETED, "  "))
        .isEqualTo(SingleRunOutcome.COMPLETED);
  }

  @Test
  @DisplayName("COMPLETED 状态遇到未知 terminalReason 仍按自然收尾，不被任何字符串拖成 PARTIAL")
  void unknownReasonOnCompletedIsNotPartial() {
    assertThat(SingleRunOutcome.from(RunStatus.COMPLETED, "SOMETHING_NEW"))
        .isEqualTo(SingleRunOutcome.COMPLETED);
  }

  @Test
  @DisplayName("取消 / 超时 / 失败按 RunStatus 同名映射，不被 terminalReason 改写")
  void nonCompletedStatusesMapDirectly() {
    assertThat(SingleRunOutcome.from(RunStatus.CANCELLED, "USER_CANCELLED"))
        .isEqualTo(SingleRunOutcome.CANCELLED);
    assertThat(SingleRunOutcome.from(RunStatus.TIMED_OUT, "DEADLINE_EXCEEDED"))
        .isEqualTo(SingleRunOutcome.TIMED_OUT);
    assertThat(SingleRunOutcome.from(RunStatus.FAILED, "INTERNAL_ERROR"))
        .isEqualTo(SingleRunOutcome.FAILED);
    // 即便终态原因像「提前停止」，取消仍优先保留取消。
    assertThat(SingleRunOutcome.from(RunStatus.CANCELLED, "MAX_ITERATIONS"))
        .isEqualTo(SingleRunOutcome.CANCELLED);
    assertThat(SingleRunOutcome.from(RunStatus.TIMED_OUT, "REPEATED_FAILURE"))
        .isEqualTo(SingleRunOutcome.TIMED_OUT);
  }

  @Test
  @DisplayName("null 与非终态状态按 FAILED，不伪造「进行中」的结果")
  void nullAndNonTerminalFallBackToFailed() {
    assertThat(SingleRunOutcome.from(null, "COMPLETED")).isEqualTo(SingleRunOutcome.FAILED);
    assertThat(SingleRunOutcome.from(RunStatus.ACCEPTED, "COMPLETED"))
        .isEqualTo(SingleRunOutcome.FAILED);
    assertThat(SingleRunOutcome.from(RunStatus.RUNNING, null)).isEqualTo(SingleRunOutcome.FAILED);
    assertThat(SingleRunOutcome.from(RunStatus.WAITING_INPUT, null))
        .isEqualTo(SingleRunOutcome.FAILED);
  }

  @Test
  @DisplayName("REJECTED 只作为前置拒绝的派生态存在，默认停止原因与自身同值")
  void rejectedIsItsOwnClass() {
    assertThat(SingleRunOutcome.REJECTED.defaultStopReason()).isEqualTo("REJECTED");
    assertThat(SingleRunOutcome.PARTIAL.defaultStopReason()).isEqualTo("COMPLETED");
  }
}
