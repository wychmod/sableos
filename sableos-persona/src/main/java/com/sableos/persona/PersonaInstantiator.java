package com.sableos.persona;

import com.sableos.core.agent.AgentLoader;
import com.sableos.core.agent.AgentStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;

/**
 * 严格 copy-in：把人格正文与显式运行参数合并为一份完全独立的 AGENT.md。
 *
 * <p>生成内容只带来源注释，不写 {@code persona_id} 之类运行期引用字段；之后源人格修改或删除不会改变这份文件。
 */
public final class PersonaInstantiator {

  private static final String FENCE = "---";
  private static final String LINE_BREAK = "\n";
  private static final String SOURCE_COMMENT_PREFIX = "<!-- instantiated-from: ";
  private static final String MAX_ITERATIONS = "max_iterations";
  private static final String MAX_HISTORY_TURNS = "max_history_turns";
  private static final String TEMPERATURE = "temperature";

  private final Set<String> knownTools;
  private final boolean toolKnowledgeAvailable;
  private final Map<String, String> providerDefaultModels;

  /**
   * @param knownTools 已注册工具；null 表示当前上下文无法得知注册表，不产生工具告警
   */
  public PersonaInstantiator(Set<String> knownTools) {
    this(knownTools, null);
  }

  /**
   * @param knownTools 已注册工具；null 表示当前上下文无法得知注册表，不产生工具告警
   * @param providerDefaultModels 已配置 provider → 默认模型；null 表示不校验证书清单，非 null 时未知 provider
   *     或空默认模型都会在渲染前拒绝
   */
  public PersonaInstantiator(Set<String> knownTools, Map<String, String> providerDefaultModels) {
    this.toolKnowledgeAvailable = knownTools != null;
    this.knownTools = knownTools == null ? Set.of() : Set.copyOf(knownTools);
    if (providerDefaultModels == null) {
      this.providerDefaultModels = null;
    } else {
      Map<String, String> copy = new LinkedHashMap<>();
      for (Map.Entry<String, String> entry : providerDefaultModels.entrySet()) {
        if (!isBlank(entry.getKey())) {
          copy.put(entry.getKey().trim(), isBlank(entry.getValue()) ? "" : entry.getValue().trim());
        }
      }
      this.providerDefaultModels = Map.copyOf(copy);
    }
  }

  /** 生成预览或最终写盘内容；不读写文件系统。 */
  public PersonaInstantiation build(
      Persona persona, PersonaInstantiateRequest request, AgentLoader agentLoader) {
    if (persona == null) {
      throw new PersonaException(PersonaErrorCode.PERSONA_NOT_FOUND, "人格不存在");
    }
    if (request == null) {
      throw new PersonaException(PersonaErrorCode.PROVIDER_REQUIRED, "实例化请求不能为空");
    }
    String agentName = requireAgentName(request.agentName());
    PersonaProviderSelection provider = requireProvider(request.provider());
    List<String> tools = finalTools(persona, request.tools());
    String markdown = render(persona, agentName, provider, tools, request.description());
    try {
      agentLoader.parse(markdown, agentName);
    } catch (IllegalArgumentException e) {
      throw new PersonaException(
          PersonaErrorCode.INVALID_PERSONA_DEFINITION,
          "生成的 AGENT.md 未通过 AgentLoader 校验：" + safe(e.getMessage()),
          e);
    }
    return new PersonaInstantiation(
        persona.id(),
        persona.source(),
        agentName,
        markdown,
        warnings(tools),
        request.previewOnly(),
        false);
  }

  private static String requireAgentName(String value) {
    String agentName = value == null ? null : value.trim();
    if (!AgentStore.isValidName(agentName)) {
      throw new PersonaException(
          PersonaErrorCode.INVALID_AGENT_NAME, "非法 Agent 名：只允许字母、数字、点、下划线与连字符，最长 64，且不得为 ..");
    }
    return agentName;
  }

  private PersonaProviderSelection requireProvider(PersonaProviderSelection provider) {
    if (provider == null || isBlank(provider.name())) {
      throw new PersonaException(PersonaErrorCode.PROVIDER_REQUIRED, "实例化必须显式提供 provider.name");
    }
    String name = provider.name().trim();
    if (providerDefaultModels != null && !providerDefaultModels.containsKey(name)) {
      throw new PersonaException(
          PersonaErrorCode.PROVIDER_REQUIRED, "provider 未在 sableos.providers 清单登记：" + safe(name));
    }
    String model = isBlank(provider.model()) ? null : provider.model().trim();
    if (model == null) {
      if (providerDefaultModels == null) {
        throw new PersonaException(PersonaErrorCode.PROVIDER_REQUIRED, "实例化必须提供 provider.model");
      }
      model = providerDefaultModels.get(name);
      if (isBlank(model)) {
        throw new PersonaException(
            PersonaErrorCode.PROVIDER_REQUIRED, "provider 未配置默认 model，请显式传入 model：" + safe(name));
      }
    }
    return new PersonaProviderSelection(name, model);
  }

  private static List<String> finalTools(Persona persona, List<String> overrides) {
    if (overrides != null) {
      LinkedHashSet<String> tools = new LinkedHashSet<>();
      for (String tool : overrides) {
        if (!isBlank(tool)) {
          tools.add(tool.trim());
        }
      }
      return List.copyOf(tools);
    }
    return persona.recommendedTools();
  }

  private String render(
      Persona persona,
      String agentName,
      PersonaProviderSelection provider,
      List<String> tools,
      String descriptionOverride) {
    Map<String, Object> frontmatter = new LinkedHashMap<>();
    frontmatter.put("name", agentName);
    frontmatter.put("description", description(persona, descriptionOverride));
    frontmatter.put("identity", identity(persona));
    frontmatter.put("provider", providerSection(persona, provider));
    frontmatter.put("tools", tools);
    frontmatter.put("settings", settingsSection(persona));
    return FENCE
        + LINE_BREAK
        + yaml(frontmatter)
        + FENCE
        + LINE_BREAK
        + LINE_BREAK
        + persona.body().strip()
        + LINE_BREAK
        + LINE_BREAK
        + SOURCE_COMMENT_PREFIX
        + persona.source().name()
        + ":"
        + persona.id()
        + " -->"
        + LINE_BREAK;
  }

  private static String description(Persona persona, String override) {
    return isBlank(override) ? persona.summary() : override.trim();
  }

  private static Map<String, Object> identity(Persona persona) {
    Map<String, Object> identity = new LinkedHashMap<>();
    identity.put("agent_name", persona.name());
    identity.put("prompt", persona.summary());
    return identity;
  }

  private static Map<String, Object> providerSection(
      Persona persona, PersonaProviderSelection provider) {
    Map<String, Object> section = new LinkedHashMap<>();
    section.put("name", provider.name());
    section.put("model", provider.model());
    Object temperature = persona.recommendedSettings().get(TEMPERATURE);
    if (temperature instanceof Number number) {
      section.put(TEMPERATURE, number.doubleValue());
    }
    return section;
  }

  private static Map<String, Object> settingsSection(Persona persona) {
    Map<String, Object> settings = new LinkedHashMap<>();
    Object maxIterations = persona.recommendedSettings().get(MAX_ITERATIONS);
    if (maxIterations instanceof Number number) {
      settings.put(MAX_ITERATIONS, number.intValue());
    }
    Object maxHistoryTurns = persona.recommendedSettings().get(MAX_HISTORY_TURNS);
    if (maxHistoryTurns instanceof Number number) {
      settings.put(MAX_HISTORY_TURNS, number.intValue());
    }
    return settings;
  }

  private List<String> warnings(List<String> tools) {
    if (!toolKnowledgeAvailable) {
      return List.of();
    }
    List<String> warnings = new ArrayList<>();
    for (String tool : tools) {
      if (!knownTools.contains(tool)) {
        warnings.add("tool not registered: " + tool);
      }
    }
    return List.copyOf(warnings);
  }

  private static String yaml(Map<String, Object> frontmatter) {
    DumperOptions options = new DumperOptions();
    options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
    options.setPrettyFlow(true);
    options.setIndent(2);
    return new Yaml(options).dump(frontmatter);
  }

  private static boolean isBlank(String value) {
    return value == null || value.isBlank();
  }

  private static String safe(String value) {
    return value == null ? null : value.replaceAll("[\r\n]", "_");
  }
}
