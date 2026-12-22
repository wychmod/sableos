package com.sableos.persona;

import java.util.List;

/** 人格列表与坏文件诊断；坏条目不阻断其余合法条目。 */
public record PersonaListing(List<Persona> items, List<PersonaDiagnostic> diagnostics) {

  public PersonaListing {
    items = items == null ? List.of() : List.copyOf(items);
    diagnostics = diagnostics == null ? List.of() : List.copyOf(diagnostics);
  }
}
