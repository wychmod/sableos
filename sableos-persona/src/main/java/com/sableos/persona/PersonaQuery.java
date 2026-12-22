package com.sableos.persona;

/**
 * 人格检索条件。每个空字段表示不筛选；keyword 匹配 id、name、summary 与 tags。
 *
 * @param source null 表示全部来源
 * @param category 分类（大小写不敏感）
 * @param keyword 关键词（大小写不敏感）
 */
public record PersonaQuery(PersonaSource source, String category, String keyword) {

  public PersonaQuery {
    category = normalize(category);
    keyword = normalize(keyword);
  }

  /** 不筛选。 */
  public static PersonaQuery all() {
    return new PersonaQuery(null, null, null);
  }

  private static String normalize(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    return value.trim();
  }
}
