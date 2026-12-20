package com.sableos.persona;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** PERSONA.md 的唯一解析与序列化入口。 */
public final class PersonaMarkdownCodec {

  /** 自定义人格目录下的规范文件名。 */
  public static final String FILE_NAME = "PERSONA.md";

  /** 单份人格文件默认上限（256 KiB）。 */
  public static final int DEFAULT_MAX_FILE_BYTES = 256 * 1024;

  /** 人格 id 只允许小写字母、数字与连字符，长度 2..63。 */
  public static final Pattern ID_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9-]{1,62}$");

  private static final String FENCE = "---";
  private static final String LINE_BREAK = "\n";
  private static final int MIN_FENCE_LINES = 3;
  private static final Set<String> FORBIDDEN_KEY_NAMES =
      Set.of("apikey", "token", "secret", "password", "credential", "credentials");
  private static final String[] FORBIDDEN_KEY_FRAGMENTS = {
    "apikey", "secretkey", "privatekey", "accesskey", "accesstoken", "clientsecret"
  };

  /** 解析字节内容；先做大小与严格 UTF-8 校验，再解析 frontmatter。 */
  public Persona parse(byte[] bytes, PersonaSource source, int maxBytes) {
    if (bytes == null) {
      throw invalid("人格文件内容为空");
    }
    if (bytes.length > maxBytes) {
      throw new PersonaException(
          PersonaErrorCode.CONTENT_TOO_LARGE,
          "人格文件超过上限：actual=" + bytes.length + ", max=" + maxBytes);
    }
    try {
      String markdown =
          StandardCharsets.UTF_8
              .newDecoder()
              .onMalformedInput(CodingErrorAction.REPORT)
              .onUnmappableCharacter(CodingErrorAction.REPORT)
              .decode(ByteBuffer.wrap(bytes))
              .toString();
      return parse(markdown, source);
    } catch (CharacterCodingException e) {
      throw new PersonaException(PersonaErrorCode.INVALID_UTF8, "人格文件不是合法 UTF-8", e);
    }
  }

  /** 解析文本内容。 */
  public Persona parse(String markdown, PersonaSource source) {
    if (source == null) {
      throw invalid("人格来源不能为空");
    }
    ParsedMarkdown parsed = split(markdown);
    Map<String, Object> frontmatter = loadFrontmatter(parsed.frontmatter());
    rejectCredentialKeys(frontmatter);
    return toPersona(frontmatter, parsed.body(), source);
  }

  /** 解析一份自定义人格写入草稿；调用方仍负责与路径 id 做一致性校验。 */
  public PersonaDraft parseDraft(String markdown) {
    return PersonaDraft.from(parse(markdown, PersonaSource.CUSTOM));
  }

  /** 把草稿序列化为带 YAML frontmatter 的 PERSONA.md。 */
  public String serialize(PersonaDraft draft, int maxBytes) {
    validateDraft(draft);
    Map<String, Object> frontmatter = new LinkedHashMap<>();
    frontmatter.put("id", draft.id());
    frontmatter.put("name", draft.name());
    frontmatter.put("category", draft.category());
    frontmatter.put("summary", draft.summary());
    frontmatter.put("tags", draft.tags());
    frontmatter.put("version", draft.version());
    frontmatter.put("recommended_tools", draft.recommendedTools());
    frontmatter.put("recommended_settings", draft.recommendedSettings());
    String markdown = render(frontmatter, draft.body());
    int bytes = markdown.getBytes(StandardCharsets.UTF_8).length;
    if (bytes > maxBytes) {
      throw new PersonaException(
          PersonaErrorCode.CONTENT_TOO_LARGE, "人格文件超过上限：actual=" + bytes + ", max=" + maxBytes);
    }
    return markdown;
  }

  /** 校验 id 的路径安全形态。 */
  public static void requireValidId(String id) {
    if (id == null || !ID_PATTERN.matcher(id).matches()) {
      throw new PersonaException(
          PersonaErrorCode.INVALID_PERSONA_ID, "非法人格 id：只允许小写字母、数字与连字符，长度 2..63");
    }
  }

  private static void validateDraft(PersonaDraft draft) {
    if (draft == null) {
      throw invalid("人格草稿不能为空");
    }
    requireValidId(draft.id());
    requireText(draft.name(), "name");
    requireText(draft.category(), "category");
    requireText(draft.summary(), "summary");
    requireText(draft.body(), "正文");
    if (draft.version() < 1) {
      throw invalid("version 必须为正整数");
    }
    rejectCredentialKeys(draft.recommendedSettings());
  }

  private static Persona toPersona(
      Map<String, Object> frontmatter, String body, PersonaSource source) {
    String id = requireText(frontmatter.get("id"), "id");
    requireValidId(id);
    String name = requireText(frontmatter.get("name"), "name");
    String category = requireText(frontmatter.get("category"), "category");
    String summary = requireText(frontmatter.get("summary"), "summary");
    int version = positiveInt(frontmatter.get("version"), 1, "version");
    return new Persona(
        id,
        name,
        category,
        summary,
        stringList(frontmatter.get("tags"), "tags"),
        version,
        stringList(frontmatter.get("recommended_tools"), "recommended_tools"),
        settings(frontmatter.get("recommended_settings")),
        body,
        source,
        source == PersonaSource.BUILTIN);
  }

  private static Map<String, Object> loadFrontmatter(String frontmatter) {
    if (frontmatter == null || frontmatter.isBlank()) {
      throw invalid("frontmatter 不能为空");
    }
    LoaderOptions options = new LoaderOptions();
    options.setAllowDuplicateKeys(false);
    options.setMaxAliasesForCollections(50);
    try {
      Object loaded = new Yaml(new SafeConstructor(options)).load(frontmatter);
      if (!(loaded instanceof Map<?, ?> map)) {
        throw invalid("frontmatter 必须是 YAML 映射");
      }
      return stringKeyedMap(map, "frontmatter");
    } catch (PersonaException e) {
      throw e;
    } catch (RuntimeException e) {
      throw new PersonaException(
          PersonaErrorCode.INVALID_PERSONA_DEFINITION, "frontmatter YAML 解析失败", e);
    }
  }

  private static ParsedMarkdown split(String markdown) {
    if (markdown == null) {
      throw invalid("人格文件内容为空");
    }
    String normalized = markdown.replace("\r\n", LINE_BREAK).replace('\r', '\n');
    String[] lines = normalized.split("\n", -1);
    if (lines.length < MIN_FENCE_LINES || !FENCE.equals(lines[0].trim())) {
      throw invalid("人格文件必须以 --- frontmatter 开头");
    }
    int closing = -1;
    for (int index = 1; index < lines.length; index++) {
      if (FENCE.equals(lines[index].trim())) {
        closing = index;
        break;
      }
    }
    if (closing < 0) {
      throw invalid("frontmatter 缺少结束 ---");
    }
    String frontmatter = String.join(LINE_BREAK, List.of(lines).subList(1, closing));
    String body =
        String.join(LINE_BREAK, List.of(lines).subList(closing + 1, lines.length)).strip();
    if (body.isBlank()) {
      throw invalid("人格正文不能为空");
    }
    return new ParsedMarkdown(frontmatter, body);
  }

  private static String render(Map<String, Object> frontmatter, String body) {
    DumperOptions options = new DumperOptions();
    options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
    options.setPrettyFlow(true);
    options.setIndent(2);
    String yamlText = new Yaml(options).dump(frontmatter);
    return FENCE
        + LINE_BREAK
        + yamlText
        + FENCE
        + LINE_BREAK
        + LINE_BREAK
        + body.strip()
        + LINE_BREAK;
  }

  private static Map<String, Object> settings(Object value) {
    if (value == null) {
      return Map.of();
    }
    if (!(value instanceof Map<?, ?> map)) {
      throw invalid("recommended_settings 必须是 YAML 映射");
    }
    return immutableStringMap(map, "recommended_settings");
  }

  private static Map<String, Object> stringKeyedMap(Map<?, ?> map, String field) {
    Map<String, Object> copy = new LinkedHashMap<>();
    for (Map.Entry<?, ?> entry : map.entrySet()) {
      if (!(entry.getKey() instanceof String key) || key.isBlank()) {
        throw invalid(field + " 的键必须是非空字符串");
      }
      copy.put(key, entry.getValue());
    }
    return copy;
  }

  private static Map<String, Object> immutableStringMap(Map<?, ?> map, String field) {
    Map<String, Object> copy = new LinkedHashMap<>();
    for (Map.Entry<?, ?> entry : map.entrySet()) {
      if (!(entry.getKey() instanceof String key) || key.isBlank()) {
        throw invalid(field + " 的键必须是非空字符串");
      }
      copy.put(key, immutableValue(entry.getValue(), field));
    }
    return Collections.unmodifiableMap(copy);
  }

  private static Object immutableValue(Object value, String field) {
    if (value == null) {
      throw invalid(field + " 不允许 null 值");
    }
    if (value instanceof Map<?, ?> map) {
      return immutableStringMap(map, field);
    }
    if (value instanceof List<?> list) {
      List<Object> copy = new ArrayList<>();
      for (Object element : list) {
        copy.add(immutableValue(element, field));
      }
      return List.copyOf(copy);
    }
    if (value instanceof String || value instanceof Number || value instanceof Boolean) {
      return value;
    }
    throw invalid(field + " 只允许字符串、数字、布尔、列表与映射");
  }

  private static List<String> stringList(Object value, String field) {
    if (value == null) {
      return List.of();
    }
    if (!(value instanceof List<?> list)) {
      throw invalid(field + " 必须是字符串列表");
    }
    LinkedHashSet<String> values = new LinkedHashSet<>();
    for (Object element : list) {
      String text = requireText(element, field);
      values.add(text);
    }
    return List.copyOf(values);
  }

  private static int positiveInt(Object value, int defaultValue, String field) {
    if (value == null) {
      return defaultValue;
    }
    if (!(value instanceof Number number)) {
      throw invalid(field + " 必须是正整数");
    }
    int parsed = number.intValue();
    if (parsed < 1) {
      throw invalid(field + " 必须是正整数");
    }
    return parsed;
  }

  private static String requireText(Object value, String field) {
    if (!(value instanceof String text) || text.isBlank()) {
      throw invalid(field + " 必须是非空字符串");
    }
    return text.trim();
  }

  /** 递归拒绝常见的明文凭据键；值不会被记录或回显。 */
  public static void rejectCredentialKeys(Object node) {
    if (node instanceof Map<?, ?> map) {
      for (Map.Entry<?, ?> entry : map.entrySet()) {
        if (entry.getKey() instanceof String key && isCredentialKey(key)) {
          throw new PersonaException(
              PersonaErrorCode.CREDENTIAL_KEY_FORBIDDEN,
              "frontmatter 不允许明文凭据键：" + key.replaceAll("[\r\n]", "_"));
        }
        rejectCredentialKeys(entry.getValue());
      }
      return;
    }
    if (node instanceof List<?> list) {
      for (Object element : list) {
        rejectCredentialKeys(element);
      }
    }
  }

  private static boolean isCredentialKey(String key) {
    String normalized =
        key.toLowerCase(Locale.ROOT).replace("-", "").replace("_", "").replace(" ", "");
    if (FORBIDDEN_KEY_NAMES.contains(normalized)) {
      return true;
    }
    for (String fragment : FORBIDDEN_KEY_FRAGMENTS) {
      if (normalized.contains(fragment)) {
        return true;
      }
    }
    return normalized.startsWith("token")
        || normalized.startsWith("secret")
        || normalized.startsWith("password");
  }

  private static PersonaException invalid(String message) {
    return new PersonaException(PersonaErrorCode.INVALID_PERSONA_DEFINITION, message);
  }

  private record ParsedMarkdown(String frontmatter, String body) {}
}
