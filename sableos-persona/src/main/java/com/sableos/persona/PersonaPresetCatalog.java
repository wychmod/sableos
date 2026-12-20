package com.sableos.persona;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 随 JAR 内置的 12 份只读人格预设。
 *
 * <p>启动期按固定 id 清单逐份加载，数量、Schema、编码或大小任一不合法即快速失败——预设缺一份却静默启动，会让管理台与 CLI 对同一版本给出不同结果。
 */
public final class PersonaPresetCatalog {

  /** 12 个内置预设的固定顺序（也是列表的稳定展示顺序）。 */
  public static final List<String> PRESET_IDS =
      List.of(
          "software-engineer",
          "code-reviewer",
          "qa-engineer",
          "system-architect",
          "sre-troubleshooter",
          "security-auditor",
          "product-analyst",
          "data-analyst",
          "research-assistant",
          "technical-writer",
          "support-specialist",
          "general-assistant");

  private final List<Persona> presets;
  private final Map<String, Persona> byId;

  /** 从 classpath:{@code personas/<id>.md} 加载默认预设。 */
  public PersonaPresetCatalog() {
    this(PersonaMarkdownCodec.DEFAULT_MAX_FILE_BYTES);
  }

  /** 使用自定义单文件上限加载默认预设。 */
  public PersonaPresetCatalog(int maxFileBytes) {
    this(loadClasspath(maxFileBytes), maxFileBytes, new PersonaMarkdownCodec());
  }

  private PersonaPresetCatalog(
      Map<String, String> resources, int maxFileBytes, PersonaMarkdownCodec codec) {
    List<Persona> loaded = new ArrayList<>();
    Map<String, Persona> index = new LinkedHashMap<>();
    for (String id : PRESET_IDS) {
      String markdown = resources.get(id);
      if (markdown == null) {
        throw new IllegalStateException("内置人格预设缺失：" + id);
      }
      Persona persona;
      try {
        persona = codec.parse(markdown, PersonaSource.BUILTIN);
      } catch (RuntimeException e) {
        throw new IllegalStateException("内置人格预设非法：" + id, e);
      }
      if (!id.equals(persona.id())) {
        throw new IllegalStateException(
            "内置人格预设 id 与文件名不一致：file=" + id + ", frontmatter=" + persona.id());
      }
      if (index.put(id, persona) != null) {
        throw new IllegalStateException("内置人格预设重复：" + id);
      }
      loaded.add(persona);
    }
    if (loaded.size() != PRESET_IDS.size()) {
      throw new IllegalStateException("内置人格预设数量应为 " + PRESET_IDS.size() + "，实际 " + loaded.size());
    }
    this.presets = List.copyOf(loaded);
    this.byId = Map.copyOf(index);
  }

  /**
   * 测试与未来打包工具使用的显式资源构造；仍强制 12 个固定 id 与完整 Schema。
   *
   * @param resources id（不含 .md）到完整 PERSONA.md 的映射
   */
  public static PersonaPresetCatalog fromMarkdown(Map<String, String> resources) {
    return new PersonaPresetCatalog(
        Map.copyOf(resources),
        PersonaMarkdownCodec.DEFAULT_MAX_FILE_BYTES,
        new PersonaMarkdownCodec());
  }

  /** 全部内置预设，按固定顺序。 */
  public List<Persona> all() {
    return List.copyOf(presets);
  }

  /** 按 id 精确查找。 */
  public Optional<Persona> find(String id) {
    return id == null ? Optional.empty() : Optional.ofNullable(byId.get(id));
  }

  /** id 是否与任一内置预设大小写不敏感相同（用于自定义撞名保护）。 */
  public boolean conflictsIgnoreCase(String id) {
    if (id == null) {
      return false;
    }
    for (String presetId : PRESET_IDS) {
      if (PersonaText.equalsIgnoreCase(presetId, id)) {
        return true;
      }
    }
    return false;
  }

  private static Map<String, String> loadClasspath(int maxFileBytes) {
    Map<String, String> resources = new LinkedHashMap<>();
    for (String id : PRESET_IDS) {
      String path = "personas/" + id + ".md";
      try (InputStream stream =
          PersonaPresetCatalog.class.getClassLoader().getResourceAsStream(path)) {
        if (stream == null) {
          throw new IllegalStateException("内置人格预设资源不存在：" + path);
        }
        byte[] bytes = stream.readAllBytes();
        if (bytes.length > maxFileBytes) {
          throw new IllegalStateException("内置人格预设超过上限：" + path);
        }
        resources.put(id, new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
      } catch (IOException e) {
        throw new IllegalStateException("读取内置人格预设失败：" + path, e);
      }
    }
    return resources;
  }
}
