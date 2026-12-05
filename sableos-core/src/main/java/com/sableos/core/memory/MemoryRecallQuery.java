package com.sableos.core.memory;

import java.time.Instant;

/**
 * 按需召回查询参数（027）。
 *
 * @param taskText 当前用户任务文本（相关性打分输入；可为空，退回全量归档）
 * @param maxArchivalEntries 单次最多注入的归档条目数
 * @param maxArchivalChars 归档段最大字符数（不触碰核心区）
 * @param now 判定时效的当前时刻
 */
public record MemoryRecallQuery(
    String taskText, int maxArchivalEntries, int maxArchivalChars, Instant now) {

  /** 归档条目数默认值。 */
  public static final int DEFAULT_MAX_ENTRIES = 8;

  /** 归档段字符数默认值。 */
  public static final int DEFAULT_MAX_CHARS = 2000;

  /** 不限条数与字符数的查询（仅用于兼容路径与单测）。 */
  public static MemoryRecallQuery unbounded(String taskText, Instant now) {
    return new MemoryRecallQuery(taskText, Integer.MAX_VALUE, Integer.MAX_VALUE, now);
  }
}
