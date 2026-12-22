package com.sableos.persona;

import java.util.List;
import java.util.Map;

/** 自定义人格的写入载荷（不含来源与只读标记，二者由存储边界决定）。 */
public record PersonaDraft(
    String id,
    String name,
    String category,
    String summary,
    List<String> tags,
    int version,
    List<String> recommendedTools,
    Map<String, Object> recommendedSettings,
    String body) {

  public PersonaDraft {
    tags = tags == null ? List.of() : List.copyOf(tags);
    recommendedTools = recommendedTools == null ? List.of() : List.copyOf(recommendedTools);
    recommendedSettings = recommendedSettings == null ? Map.of() : Map.copyOf(recommendedSettings);
  }

  /** 从解析后的人格取写入字段。 */
  public static PersonaDraft from(Persona persona) {
    return new PersonaDraft(
        persona.id(),
        persona.name(),
        persona.category(),
        persona.summary(),
        persona.tags(),
        persona.version(),
        persona.recommendedTools(),
        persona.recommendedSettings(),
        persona.body());
  }
}
