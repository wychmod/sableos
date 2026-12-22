package com.sableos.core.knowledge;

import java.time.Duration;

/** RRF 与检索并发参数；未知/越界值在构造期收敛，启动期由配置绑定再做上限校验。 */
public record RetrievalOptions(
    int defaultTopK,
    int maxTopK,
    int rrfK,
    double keywordWeight,
    double vectorWeight,
    Duration embeddingTimeout,
    Duration backendTimeout) {

  public RetrievalOptions {
    defaultTopK = defaultTopK <= 0 ? 5 : defaultTopK;
    maxTopK = maxTopK <= 0 ? 20 : maxTopK;
    if (defaultTopK > maxTopK) {
      defaultTopK = maxTopK;
    }
    rrfK = rrfK <= 0 ? 60 : rrfK;
    keywordWeight = keywordWeight < 0.0d ? 0.0d : keywordWeight;
    vectorWeight = vectorWeight < 0.0d ? 0.0d : vectorWeight;
    embeddingTimeout =
        embeddingTimeout == null || embeddingTimeout.isNegative() || embeddingTimeout.isZero()
            ? Duration.ofSeconds(10)
            : embeddingTimeout;
    backendTimeout =
        backendTimeout == null || backendTimeout.isNegative() || backendTimeout.isZero()
            ? Duration.ofSeconds(15)
            : backendTimeout;
  }

  public static RetrievalOptions defaults() {
    return new RetrievalOptions(
        5, 20, 60, 1.0d, 1.0d, Duration.ofSeconds(10), Duration.ofSeconds(15));
  }
}
