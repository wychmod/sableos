package com.sableos.core.session;

import java.time.Instant;

/**
 * 会话搜索条件（026）：多维筛选 + Keyset 游标 + 单页条数。
 *
 * <p>空白字符串统一归一为 {@code null}，避免“没有筛选”和“筛选空字符串”出现两套语义。关键词只匹配可见元数据（会话标识、
 * Agent、状态、渠道），不检索消息正文；正文全文检索留给独立需求。
 *
 * @param keyword 关键词（忽略大小写，最多 128 字符）
 * @param profileName Agent 名精确筛选
 * @param status 状态筛选（{@code active} / {@code archived}）
 * @param activeAfter 最后活跃时间下界（含）
 * @param activeBefore 最后活跃时间上界（含）
 * @param cursor 上一页返回的游标
 * @param limit 单页条数（1..100）
 */
public record SessionQuery(
    String keyword,
    String profileName,
    String status,
    Instant activeAfter,
    Instant activeBefore,
    String cursor,
    int limit) {

  public static final int DEFAULT_LIMIT = 20;
  public static final int MAX_LIMIT = 100;
  public static final int MAX_KEYWORD_LENGTH = 128;
  public static final int MAX_CURSOR_LENGTH = 512;

  private static final String STATUS_ACTIVE = "active";
  private static final String STATUS_ARCHIVED = "archived";

  public SessionQuery {
    keyword = normalizeBlank(keyword);
    profileName = normalizeBlank(profileName);
    status = normalizeStatus(status);
    cursor = normalizeBlank(cursor);
    if (keyword != null && keyword.length() > MAX_KEYWORD_LENGTH) {
      throw new IllegalArgumentException("搜索关键词不能超过 128 个字符");
    }
    if (cursor != null && cursor.length() > MAX_CURSOR_LENGTH) {
      throw new IllegalArgumentException("分页游标过长");
    }
    if (activeAfter != null && activeBefore != null && activeAfter.isAfter(activeBefore)) {
      throw new IllegalArgumentException("时间范围无效：activeAfter 不能晚于 activeBefore");
    }
    if (limit < 1 || limit > MAX_LIMIT) {
      throw new IllegalArgumentException("分页大小必须在 1 到 100 之间");
    }
  }

  /** 首页查询（无筛选）。 */
  public static SessionQuery firstPage(int limit) {
    return new SessionQuery(null, null, null, null, null, null, limit);
  }

  /** 复制并替换游标，其余筛选条件保持不变。 */
  public SessionQuery withCursor(String newCursor) {
    return new SessionQuery(
        keyword, profileName, status, activeAfter, activeBefore, newCursor, limit);
  }

  /** 只保留筛选维度（去掉游标与条数），用于计算游标指纹。 */
  public SessionQuery withoutCursor() {
    return new SessionQuery(keyword, profileName, status, activeAfter, activeBefore, null, limit);
  }

  private static String normalizeBlank(String value) {
    if (value == null) {
      return null;
    }
    String trimmed = value.trim();
    return trimmed.isEmpty() ? null : trimmed;
  }

  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "IMPROPER_UNICODE",
      justification = "只是把固定 ASCII 枚举值 active/archived 归一为小写；Locale.ROOT 已避免地区差异，非安全敏感比较。")
  private static String normalizeStatus(String value) {
    String normalized = normalizeBlank(value);
    if (normalized == null) {
      return null;
    }
    String lower = normalized.toLowerCase(java.util.Locale.ROOT);
    if (!STATUS_ACTIVE.equals(lower) && !STATUS_ARCHIVED.equals(lower)) {
      throw new IllegalArgumentException("状态只能是 active 或 archived");
    }
    return lower;
  }
}
