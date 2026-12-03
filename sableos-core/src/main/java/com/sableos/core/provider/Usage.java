package com.sableos.core.provider;

/**
 * 一次模型调用的 token 用量；供应商未返回的字段为 null。
 *
 * <p><b>缓存三态</b>（020 FR-005）：{@code cacheReadTokens} / {@code cacheWriteTokens} 为 null 表示上游未返回
 * （不可用），{@code 0} 表示上游明确返回零，正数为实测值。二者是 {@code promptTokens} 的分解子口径， <b>严禁</b>再加回 {@code
 * promptTokens} / {@code totalTokens}。
 *
 * @param promptTokens 输入 token（含缓存部分）
 * @param completionTokens 输出 token
 * @param totalTokens 合计 token
 * @param cacheReadTokens 缓存读取 token（prompt 的子口径；null = 不可用）
 * @param cacheWriteTokens 缓存写入 token（prompt 的子口径；null = 不可用）
 */
public record Usage(
    Integer promptTokens,
    Integer completionTokens,
    Integer totalTokens,
    Integer cacheReadTokens,
    Integer cacheWriteTokens) {

  /** 向后兼容三参构造器：缓存读写计数置 null（不可用）。 */
  public Usage(Integer promptTokens, Integer completionTokens, Integer totalTokens) {
    this(promptTokens, completionTokens, totalTokens, null, null);
  }
}
