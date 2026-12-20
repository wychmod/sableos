package com.sableos.web.api.dto;

import com.sableos.persona.PersonaListing;
import java.util.List;

/** GET /api/v1/personas 的 data 载荷。 */
public record PersonaListResponse(
    List<PersonaView> items, List<PersonaDiagnosticView> diagnostics) {

  public PersonaListResponse {
    items = items == null ? List.of() : List.copyOf(items);
    diagnostics = diagnostics == null ? List.of() : List.copyOf(diagnostics);
  }

  public static PersonaListResponse from(PersonaListing listing) {
    return new PersonaListResponse(
        listing.items().stream().map(PersonaView::from).toList(),
        listing.diagnostics().stream().map(PersonaDiagnosticView::from).toList());
  }
}
