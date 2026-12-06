package com.sableos.core.recovery;

import com.sableos.core.provider.StreamDeltaConsumer;

/**
 * OUTPUT_TRUNCATED 纯文本续写时的流式增量去重过滤器。
 *
 * <p>仅在续写开头缓冲至多 {@code min(prefix.length(), maxOverlapChars)} 字符以检测并剥离与已交付前缀尾部重复的片段， 随后直通推送净新增文本。
 */
public final class ContinuationDeltaDeduplicator implements StreamDeltaConsumer {

  private final String prefix;
  private final int maxOverlapChars;
  private final int minOverlapChars;
  private final StreamDeltaConsumer delegate;
  private final StringBuilder buffer = new StringBuilder();
  private final StringBuilder netNew = new StringBuilder();
  private boolean decided;
  private boolean finished;

  public ContinuationDeltaDeduplicator(
      String deliveredPrefix,
      int maxOverlapChars,
      int minOverlapChars,
      StreamDeltaConsumer delegate) {
    this.prefix = deliveredPrefix == null ? "" : deliveredPrefix;
    this.maxOverlapChars = Math.max(1, maxOverlapChars);
    this.minOverlapChars = Math.max(1, minOverlapChars);
    this.delegate = delegate;
  }

  @Override
  public void onTextDelta(String text, boolean streaming) {
    if (finished || text == null || text.isEmpty()) {
      return;
    }
    if (decided || prefix.isEmpty()) {
      forward(text, streaming);
      return;
    }
    buffer.append(text);
    int threshold = Math.min(prefix.length(), maxOverlapChars);
    if (buffer.length() >= threshold) {
      decideAndFlush(streaming);
    }
  }

  /** 流结束后刷新剩余缓冲中的净新增文本，返回本次续写最终净新增正文。 */
  public String finishAndGetNetNewText() {
    if (finished) {
      return netNew.toString();
    }
    finished = true;
    if (!decided && !prefix.isEmpty()) {
      decideAndFlush(true);
    }
    return netNew.toString();
  }

  private void decideAndFlush(boolean streaming) {
    decided = true;
    int overlap = overlapLength(buffer.toString());
    if (overlap > 0) {
      buffer.delete(0, overlap);
    }
    if (buffer.length() > 0) {
      String flush = buffer.toString();
      buffer.setLength(0);
      forward(flush, streaming);
    }
  }

  private int overlapLength(String incoming) {
    int limit = Math.min(Math.min(prefix.length(), maxOverlapChars), incoming.length());
    int effectiveMin = Math.min(minOverlapChars, prefix.length());
    for (int length = limit; length >= effectiveMin; length--) {
      if (prefix.regionMatches(prefix.length() - length, incoming, 0, length)) {
        return length;
      }
    }
    return 0;
  }

  private void forward(String text, boolean streaming) {
    netNew.append(text);
    if (delegate != null) {
      delegate.onTextDelta(text, streaming);
    }
  }
}
