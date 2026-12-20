package com.sableos.web.api.dto;

import com.sableos.persona.PersonaInstantiateRequest;
import com.sableos.persona.PersonaProviderSelection;
import java.util.List;

/** copy-in 实例化请求；provider 必须由调用方显式给出。 */
public record InstantiatePersonaRequest(
    String agentName,
    ProviderSelection provider,
    List<String> tools,
    String description,
    Boolean previewOnly) {

  public InstantiatePersonaRequest {
    tools = tools == null ? null : List.copyOf(tools);
  }

  public PersonaInstantiateRequest toDomain() {
    PersonaProviderSelection selection =
        provider == null ? null : new PersonaProviderSelection(provider.name(), provider.model());
    return new PersonaInstantiateRequest(
        agentName, selection, tools, description, Boolean.TRUE.equals(previewOnly));
  }

  /** 请求体内的 provider 选择。 */
  public record ProviderSelection(String name, String model) {}
}
