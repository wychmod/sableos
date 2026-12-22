package com.sableos.boot.persona;

import com.sableos.core.agent.AgentLifecycleService;
import com.sableos.core.agent.AgentLoader;
import com.sableos.core.agent.AgentStore;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.tool.SableTool;
import com.sableos.persona.PersonaBoundaryValidator;
import com.sableos.persona.PersonaInstantiator;
import com.sableos.persona.PersonaPresetCatalog;
import com.sableos.persona.PersonaService;
import com.sableos.persona.PersonaStore;
import com.sableos.provider.ProvidersProperties;
import com.sableos.tool.ToolRegistry;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 人格库装配：内置预设、文件存储、copy-in 实例化与鉴权门面。 */
@Configuration
@EnableConfigurationProperties(PersonaProperties.class)
public class PersonaConfiguration {

  @Bean
  public PersonaPresetCatalog personaPresetCatalog(PersonaProperties properties) {
    return new PersonaPresetCatalog(properties.maxFileBytes());
  }

  @Bean
  public PersonaBoundaryValidator personaBoundaryValidator(
      PersonaProperties properties, @Value("${workspace.root:.sableos}") String workspaceRoot) {
    return new PersonaBoundaryValidator(
        properties.resolveDir(workspaceRoot), properties.maxFileBytes());
  }

  @Bean
  public PersonaStore personaStore(PersonaBoundaryValidator validator) {
    return new PersonaStore(validator);
  }

  @Bean
  public PersonaInstantiator personaInstantiator(
      ToolRegistry toolRegistry, ProvidersProperties providersProperties) {
    Set<String> knownTools =
        toolRegistry.all().stream().map(SableTool::getName).collect(Collectors.toSet());
    Map<String, String> providerDefaults = new LinkedHashMap<>();
    for (ProvidersProperties.Provider provider : providersProperties.providers()) {
      if (provider.name() != null && !provider.name().isBlank()) {
        providerDefaults.put(provider.name().trim(), provider.defaultModel());
      }
    }
    return new PersonaInstantiator(knownTools, providerDefaults);
  }

  @Bean
  public PersonaService personaService(
      PersonaPresetCatalog catalog,
      PersonaStore store,
      PersonaInstantiator instantiator,
      AgentLoader agentLoader,
      AgentStore agentStore,
      AgentLifecycleService lifecycleService,
      AccessAuthorizer accessAuthorizer,
      PersonaProperties properties) {
    return PersonaService.create(
        catalog,
        store,
        instantiator,
        agentLoader,
        agentStore,
        lifecycleService,
        accessAuthorizer,
        properties.writesEnabled());
  }
}
