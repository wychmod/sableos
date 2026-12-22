package com.sableos.web.api.dto;

import com.sableos.persona.PersonaInstantiation;
import java.util.List;

/** copy-in 预览 / 创建结果。 */
public record PersonaInstantiationView(
    String personaId,
    String source,
    String agentName,
    String agentMarkdown,
    List<String> warnings,
    boolean previewOnly,
    boolean created) {

  public PersonaInstantiationView {
    warnings = warnings == null ? List.of() : List.copyOf(warnings);
  }

  public static PersonaInstantiationView from(PersonaInstantiation result) {
    return new PersonaInstantiationView(
        result.personaId(),
        result.source().name(),
        result.agentName(),
        result.agentMarkdown(),
        result.warnings(),
        result.previewOnly(),
        result.created());
  }
}
