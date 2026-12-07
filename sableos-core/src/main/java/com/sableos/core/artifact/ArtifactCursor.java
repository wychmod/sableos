package com.sableos.core.artifact;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;

/**
 * 预览分页游标（契约 §2）。
 *
 * <p>游标绑定当前范围与过滤条件：类别或排序键不匹配即视为无效请求（400），客户端不能用一个类别的游标翻另一个类别。
 *
 * @param category 生成本游标时的类别过滤（null 表示未过滤）
 * @param publishedAt 上一页末条的发布时刻
 * @param artifactId 上一页末条 ID（同一时刻的次序键）
 */
public record ArtifactCursor(ArtifactCategory category, Instant publishedAt, String artifactId) {

  private static final String PREFIX = "v1";

  /** 字段分隔符。 */
  private static final String FIELD_SEPARATOR = "|";

  /** 未过滤类别的占位符。 */
  private static final String ANY_CATEGORY = "-";

  /** 游标字段个数：前缀 / 类别 / 秒 / 纳秒 / ID。 */
  private static final int FIELD_COUNT = 5;

  /** 类别字段下标。 */
  private static final int CATEGORY_INDEX = 1;

  /** 发布时刻「秒」字段下标。 */
  private static final int EPOCH_SECOND_INDEX = 2;

  /** 发布时刻「纳秒」字段下标。 */
  private static final int EPOCH_NANO_INDEX = 3;

  /** 产物 ID 字段下标。 */
  private static final int ARTIFACT_ID_INDEX = 4;

  /** 编码为 URL 安全游标。 */
  public String encode() {
    String payload =
        PREFIX
            + FIELD_SEPARATOR
            + (category == null ? ANY_CATEGORY : category.name())
            + FIELD_SEPARATOR
            // 不用 epochMilli：PostgreSQL 的 timestamptz 保留微秒，截断会漏掉同一毫秒内的行。
            + publishedAt.getEpochSecond()
            + FIELD_SEPARATOR
            + publishedAt.getNano()
            + FIELD_SEPARATOR
            + artifactId;
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(payload.getBytes(StandardCharsets.UTF_8));
  }

  /**
   * 解析游标；类别与请求不一致、前缀或字段非法一律抛 {@link IllegalArgumentException}（映射 400）。
   *
   * @param value 客户端回传的游标
   * @param expectedCategory 本次请求的类别过滤
   */
  public static ArtifactCursor decode(String value, ArtifactCategory expectedCategory) {
    if (value == null || value.isBlank()) {
      return null;
    }
    String payload;
    try {
      payload = new String(Base64.getUrlDecoder().decode(value.trim()), StandardCharsets.UTF_8);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("无效的分页游标");
    }
    String[] parts = payload.split("\\" + FIELD_SEPARATOR, -1);
    if (parts.length != FIELD_COUNT || !PREFIX.equals(parts[0])) {
      throw new IllegalArgumentException("无效的分页游标");
    }
    ArtifactCategory category =
        ANY_CATEGORY.equals(parts[CATEGORY_INDEX])
            ? null
            : ArtifactCategory.parse(parts[CATEGORY_INDEX]);
    if (category == null && !ANY_CATEGORY.equals(parts[CATEGORY_INDEX])) {
      throw new IllegalArgumentException("无效的分页游标");
    }
    if (category != expectedCategory) {
      throw new IllegalArgumentException("分页游标与当前过滤条件不匹配");
    }
    Instant publishedAt;
    try {
      publishedAt =
          Instant.ofEpochSecond(
              Long.parseLong(parts[EPOCH_SECOND_INDEX]), Long.parseLong(parts[EPOCH_NANO_INDEX]));
    } catch (NumberFormatException | java.time.DateTimeException e) {
      throw new IllegalArgumentException("无效的分页游标");
    }
    if (parts[ARTIFACT_ID_INDEX].isBlank()) {
      throw new IllegalArgumentException("无效的分页游标");
    }
    return new ArtifactCursor(category, publishedAt, parts[ARTIFACT_ID_INDEX]);
  }
}
