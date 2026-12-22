package com.sableos.persona;

import java.util.List;

/** copy-in 结果。agentMarkdown 是最终写盘内容（预览时相同但不落盘）。 */
public record PersonaInstantiation(
    String personaId,
    PersonaSource source,
    String agentName,
    String agentMarkdown,
    List<String> warnings,
    boolean previewOnly,
    boolean created) {

  public PersonaInstantiation {
    warnings = warnings == null ? List.of() : List.copyOf(warnings);
  }
}
