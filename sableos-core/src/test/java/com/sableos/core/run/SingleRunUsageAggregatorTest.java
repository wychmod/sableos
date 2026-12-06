package com.sableos.core.run;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.provider.Usage;
import java.util.List;
import org.junit.jupiter.api.Test;

class SingleRunUsageAggregatorTest {

  @Test
  void sumsSuccessfulCallsAndPreservesMissingVersusZero() {
    SingleRunUsage usage =
        DefaultSingleRunService.aggregateUsage(
            List.of(
                call(true, new Usage(40, null, 40, 0, null)),
                call(true, new Usage(50, null, 50, 0, null))));

    assertThat(usage.promptTokens()).isEqualTo(90);
    assertThat(usage.completionTokens()).isNull();
    assertThat(usage.totalTokens()).isEqualTo(90);
    assertThat(usage.cacheReadTokens()).isZero();
    assertThat(usage.cacheWriteTokens()).isNull();
    assertThat(usage.llmCallCount()).isEqualTo(2);
    assertThat(usage.missingFields()).containsExactly("completionTokens", "cacheWriteTokens");
  }

  @Test
  void countsFailedAttemptsButDoesNotUseTheirUsage() {
    SingleRunUsage usage =
        DefaultSingleRunService.aggregateUsage(
            List.of(call(false, new Usage(1, 1, 2, 1, 1)), call(true, new Usage(10, 5, 15, 2, 3))));

    assertThat(usage.llmCallCount()).isEqualTo(2);
    assertThat(usage.promptTokens()).isEqualTo(10);
    assertThat(usage.completionTokens()).isEqualTo(5);
    assertThat(usage.totalTokens()).isEqualTo(15);
    assertThat(usage.cacheReadTokens()).isEqualTo(2);
    assertThat(usage.cacheWriteTokens()).isEqualTo(3);
    assertThat(usage.missingFields()).isEmpty();
  }

  @Test
  void cacheTokensAreNotAddedToPromptOrTotal() {
    SingleRunUsage usage =
        DefaultSingleRunService.aggregateUsage(
            List.of(call(true, new Usage(100, 20, 120, 80, 40))));

    assertThat(usage.promptTokens()).isEqualTo(100);
    assertThat(usage.totalTokens()).isEqualTo(120);
    assertThat(usage.cacheReadTokens()).isEqualTo(80);
    assertThat(usage.cacheWriteTokens()).isEqualTo(40);
  }

  @Test
  void noCallsMeansAllTokenFieldsMissing() {
    SingleRunUsage usage = DefaultSingleRunService.aggregateUsage(List.of());

    assertThat(usage.llmCallCount()).isZero();
    assertThat(usage.promptTokens()).isNull();
    assertThat(usage.missingFields())
        .containsExactly(
            "promptTokens",
            "completionTokens",
            "totalTokens",
            "cacheReadTokens",
            "cacheWriteTokens");
  }

  @Test
  void allFailedCallsKeepTokenFieldsMissing() {
    SingleRunUsage usage =
        DefaultSingleRunService.aggregateUsage(List.of(call(false, new Usage(1, 2, 3, 4, 5))));

    assertThat(usage.llmCallCount()).isEqualTo(1);
    assertThat(usage.promptTokens()).isNull();
    assertThat(usage.missingFields()).hasSize(5);
  }

  private static RunAuditReader.LlmCallAuditRecord call(boolean success, Usage usage) {
    return new RunAuditReader.LlmCallAuditRecord(
        1L,
        "session",
        "run",
        true,
        1,
        "stub",
        "stub-model",
        usage,
        "trace",
        success,
        success ? null : "failed",
        10L,
        java.time.Instant.parse("2026-12-03T00:00:00Z"));
  }
}
