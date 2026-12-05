package com.sableos.memory.extraction;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 按需召回配置（027，绑定 {@code sableos.memory.recall.*}）。
 *
 * @param maxArchivalEntries 单次最多注入的归档条目数（≥ 1，默认 8）
 * @param maxArchivalChars 归档段最大字符数（≥ 64，默认 2000）
 * @param minScore 最低相关性阈值（[0, 1]，默认 0.15）
 */
@ConfigurationProperties(prefix = "sableos.memory.recall")
public record MemoryRecallProperties(
    int maxArchivalEntries, int maxArchivalChars, double minScore) {

  /** 默认归档条目上限。 */
  public static final int DEFAULT_MAX_ENTRIES = 8;

  /** 默认归档字符上限。 */
  public static final int DEFAULT_MAX_CHARS = 2000;

  /** 归档字符数下限。 */
  public static final int MIN_MAX_CHARS = 64;

  /** 默认相关性阈值。 */
  public static final double DEFAULT_MIN_SCORE = 0.15d;

  /** 相关性阈值下界。 */
  public static final double MIN_SCORE_FLOOR = 0.0d;

  /** 相关性阈值上界。 */
  public static final double MIN_SCORE_CEILING = 1.0d;

  public MemoryRecallProperties {
    if (maxArchivalEntries <= 0) {
      maxArchivalEntries = DEFAULT_MAX_ENTRIES;
    }
    if (maxArchivalChars < MIN_MAX_CHARS) {
      maxArchivalChars = DEFAULT_MAX_CHARS;
    }
    if (minScore < MIN_SCORE_FLOOR || minScore > MIN_SCORE_CEILING) {
      minScore = DEFAULT_MIN_SCORE;
    }
  }

  /** 默认值。 */
  public static MemoryRecallProperties defaults() {
    return new MemoryRecallProperties(DEFAULT_MAX_ENTRIES, DEFAULT_MAX_CHARS, DEFAULT_MIN_SCORE);
  }
}
