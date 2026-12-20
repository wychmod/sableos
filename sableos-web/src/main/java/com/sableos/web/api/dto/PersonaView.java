package com.sableos.web.api.dto;

import com.sableos.persona.Persona;
import java.util.List;
import java.util.Map;

/** 人格列表 / 详情公开视图。 */
public record PersonaView(
    String id,
    String name,
    String category,
    String summary,
    List<String> tags,
    int version,
    List<String> recommendedTools,
    Map<String, Object> recommendedSettings,
    String body,
    String source,
    boolean readonly) {

  public PersonaView {
    tags = tags == null ? List.of() : List.copyOf(tags);
    recommendedTools = recommendedTools == null ? List.of() : List.copyOf(recommendedTools);
    recommendedSettings = recommendedSettings == null ? Map.of() : Map.copyOf(recommendedSettings);
  }

  public static PersonaView from(Persona persona) {
    return new PersonaView(
        persona.id(),
        persona.name(),
        persona.category(),
        persona.summary(),
        persona.tags(),
        persona.version(),
        persona.recommendedTools(),
        persona.recommendedSettings(),
        persona.body(),
        persona.source().name(),
        persona.readonly());
  }
}
