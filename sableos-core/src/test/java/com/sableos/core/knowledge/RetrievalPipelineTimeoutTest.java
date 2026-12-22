package com.sableos.core.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 检索超时必须立刻返回，不能因为执行器 close() 等待不响应中断的上游而挂住。 */
class RetrievalPipelineTimeoutTest {

  @Test
  @DisplayName("关键词子任务忽略中断时，小超时仍快速返回")
  void timeoutReturnsPromptlyWhenSubtaskIgnoresInterrupt() {
    RetrievalPipeline pipeline =
        new RetrievalPipeline(
            new RetrievalOptions(
                5, 20, 60, 1.0d, 1.0d, Duration.ofMillis(120), Duration.ofMillis(120)));
    long started = System.nanoTime();

    assertThatThrownBy(
            () ->
                pipeline.retrieve(
                    new KnowledgeSearchRequest("kb_timeout", "query", 5),
                    "kgen_1",
                    null,
                    (kbId, query, limit) -> {
                      ignoreInterruptionFor(Duration.ofSeconds(5));
                      return List.of();
                    },
                    null))
        .isInstanceOfSatisfying(
            KnowledgeException.class,
            error -> assertThat(error.code()).isEqualTo(KnowledgeErrorCode.SEARCH_FAILED));

    long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    assertThat(elapsedMillis).isLessThan(1_500L);
  }

  private static void ignoreInterruptionFor(Duration duration) {
    long deadline = System.nanoTime() + duration.toNanos();
    while (System.nanoTime() < deadline) {
      try {
        Thread.sleep(20L);
      } catch (InterruptedException ignored) {
        // 故意忽略中断，模拟不配合取消的 JDBC / HTTP 客户端。
      }
    }
  }
}
