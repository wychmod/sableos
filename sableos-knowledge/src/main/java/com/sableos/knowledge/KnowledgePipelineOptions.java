package com.sableos.knowledge;

import java.time.Duration;

/** 两段式索引构建的可调边界；所有值在构造期收敛到安全区间。 */
public record KnowledgePipelineOptions(
    int embeddingConcurrency, int maxPendingChunks, Duration buildWaitTimeout) {

  public KnowledgePipelineOptions {
    embeddingConcurrency = Math.max(1, Math.min(embeddingConcurrency, 64));
    maxPendingChunks = Math.max(1, Math.min(maxPendingChunks, 4096));
    buildWaitTimeout =
        buildWaitTimeout == null || buildWaitTimeout.isNegative() || buildWaitTimeout.isZero()
            ? Duration.ofMinutes(5)
            : buildWaitTimeout;
  }

  public static KnowledgePipelineOptions defaults() {
    return new KnowledgePipelineOptions(4, 256, Duration.ofMinutes(5));
  }
}
