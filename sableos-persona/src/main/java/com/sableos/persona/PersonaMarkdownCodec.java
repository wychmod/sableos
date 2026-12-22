package com.sableos.persona;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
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
  private static final int MAX_YAML_DEPTH = 64;
  private static final int MAX_YAML_ALIASES = 50;
  private static final int MAX_YAML_CODE_POINTS = DEFAULT_MAX_FILE_BYTES;
  private static final Set<String> CREDENTIAL_SEGMENTS =
      Set.of(
          "token",
          "tokens",
          "secret",
          "secrets",
          "password",
          "passwords",
          "passwd",
          "credential",
          "credentials",
          "passphrase",
          "passphrases",
          "apikey",
          "privatekey");
  private static final Set<String> CREDENTIAL_COMPOSITES =
      Set.of("apikey", "secretkey", "privatekey", "accesskey", "clientsecret");
  private static final Set<String> CREDENTIAL_SUFFIXES =
      Set.of(
          "token",
          "secret",
          "password",
          "passwd",
          "credential",
          "credentials",
          "apikey",
          "privatekey",
          "passphrase");
  private static final Set<String> TOKEN_COUNT_QUALIFIERS =
      Set.of(
          "max",
          "min",
          "limit",
          "budget",
          "num",
          "number",
          "total",
          "output",
          "input",
          "prompt",
          "completion",
          "context",
          "reserved",
          "available",
          "window",
          "usage",
          "used",
          "count");
  private static final Set<String> TOKEN_CREDENTIAL_QUALIFIERS =
      Set.of(
          "api", "auth", "access", "refresh", "bearer", "id", "session", "csrf", "oauth", "client",
          "webhook", "signing");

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
    options.setAllowRecursiveKeys(false);
    options.setMaxAliasesForCollections(MAX_YAML_ALIASES);
    options.setNestingDepthLimit(MAX_YAML_DEPTH);
    options.setCodePointLimit(MAX_YAML_CODE_POINTS);
    try {
      Object loaded = new Yaml(new SafeConstructor(options)).load(frontmatter);
      if (!(loaded instanceof Map<?, ?> map)) {
        throw invalid("frontmatter 必须是 YAML 映射");
      }
      return stringKeyedMap(map, "frontmatter");
    } catch (PersonaException e) {
      throw e;
    } catch (StackOverflowError e) {
      throw new PersonaException(
          PersonaErrorCode.INVALID_PERSONA_DEFINITION, "frontmatter YAML 嵌套过深或存在循环引用", e);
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
    return immutableStringMap(map, field, newIdentitySet(), 0);
  }

  private static Map<String, Object> immutableStringMap(
      Map<?, ?> map, String field, Set<Object> active, int depth) {
    requireDepth(depth, field);
    enterContainer(map, active, field);
    Map<String, Object> copy = new LinkedHashMap<>();
    try {
      for (Map.Entry<?, ?> entry : map.entrySet()) {
        if (!(entry.getKey() instanceof String key) || key.isBlank()) {
          throw invalid(field + " 的键必须是非空字符串");
        }
        copy.put(key, immutableValue(entry.getValue(), field, active, depth + 1));
      }
    } finally {
      active.remove(map);
    }
    return Collections.unmodifiableMap(copy);
  }

  private static Object immutableValue(Object value, String field, Set<Object> active, int depth) {
    requireDepth(depth, field);
    if (value == null) {
      throw invalid(field + " 不允许 null 值");
    }
    if (value instanceof Map<?, ?> map) {
      return immutableStringMap(map, field, active, depth);
    }
    if (value instanceof List<?> list) {
      enterContainer(list, active, field);
      List<Object> copy = new ArrayList<>();
      try {
        for (Object element : list) {
          copy.add(immutableValue(element, field, active, depth + 1));
        }
      } finally {
        active.remove(list);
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
    Deque<Traversal> stack = new ArrayDeque<>();
    Set<Object> active = newIdentitySet();
    stack.push(new Traversal(node, 0, false));
    while (!stack.isEmpty()) {
      Traversal frame = stack.pop();
      Object value = frame.value();
      if (frame.leaving()) {
        active.remove(value);
        continue;
      }
      if (!(value instanceof Map<?, ?>) && !(value instanceof List<?>)) {
        continue;
      }
      requireDepth(frame.depth(), "frontmatter");
      enterContainer(value, active, "frontmatter");
      stack.push(new Traversal(value, frame.depth(), true));
      if (value instanceof Map<?, ?> map) {
        for (Map.Entry<?, ?> entry : map.entrySet()) {
          if (entry.getKey() instanceof String key && isCredentialKey(key)) {
            throw new PersonaException(
                PersonaErrorCode.CREDENTIAL_KEY_FORBIDDEN,
                "frontmatter 不允许明文凭据键：" + key.replaceAll("[\r\n]", "_"));
          }
          stack.push(new Traversal(entry.getValue(), frame.depth() + 1, false));
        }
      } else {
        for (Object element : (List<?>) value) {
          stack.push(new Traversal(element, frame.depth() + 1, false));
        }
      }
    }
  }

  private static boolean isCredentialKey(String key) {
    List<String> segments = keySegments(key);
    String collapsed = String.join("", segments);
    for (String composite : CREDENTIAL_COMPOSITES) {
      if (collapsed.contains(composite)) {
        return true;
      }
    }
    for (String suffix : CREDENTIAL_SUFFIXES) {
      if (collapsed.endsWith(suffix)) {
        return true;
      }
    }
    boolean containsCredentialSegment = false;
    boolean containsNonTokenCredentialSegment = false;
    boolean containsTokenSegment = false;
    boolean containsCountQualifier = false;
    boolean containsTokenCredentialQualifier = false;
    for (String segment : segments) {
      containsCredentialSegment |= CREDENTIAL_SEGMENTS.contains(segment);
      boolean tokenSegment = "token".equals(segment) || "tokens".equals(segment);
      containsTokenSegment |= tokenSegment;
      containsNonTokenCredentialSegment |= CREDENTIAL_SEGMENTS.contains(segment) && !tokenSegment;
      containsCountQualifier |= TOKEN_COUNT_QUALIFIERS.contains(segment);
      containsTokenCredentialQualifier |= TOKEN_CREDENTIAL_QUALIFIERS.contains(segment);
    }
    if (containsTokenSegment
        && containsCountQualifier
        && !containsTokenCredentialQualifier
        && !containsNonTokenCredentialSegment) {
      return false;
    }
    return containsCredentialSegment;
  }

  private static List<String> keySegments(String key) {
    List<String> segments = new ArrayList<>();
    StringBuilder current = new StringBuilder();
    for (int index = 0; index < key.length(); index++) {
      char character = key.charAt(index);
      if (!Character.isLetterOrDigit(character)) {
        addSegment(segments, current);
        continue;
      }
      if (Character.isUpperCase(character) && current.length() > 0) {
        char previous = key.charAt(index - 1);
        boolean afterLowerOrDigit = Character.isLowerCase(previous) || Character.isDigit(previous);
        boolean acronymBoundary =
            Character.isUpperCase(previous)
                && index + 1 < key.length()
                && Character.isLowerCase(key.charAt(index + 1));
        if (afterLowerOrDigit || acronymBoundary) {
          addSegment(segments, current);
        }
      }
      current.append(Character.toLowerCase(character));
    }
    addSegment(segments, current);
    return segments;
  }

  private static void addSegment(List<String> segments, StringBuilder current) {
    if (current.length() > 0) {
      segments.add(current.toString().toLowerCase(Locale.ROOT));
      current.setLength(0);
    }
  }

  private static Set<Object> newIdentitySet() {
    return Collections.newSetFromMap(new IdentityHashMap<>());
  }

  private static void enterContainer(Object value, Set<Object> active, String field) {
    if (!active.add(value)) {
      throw invalid(field + " 存在循环引用");
    }
  }

  private static void requireDepth(int depth, String field) {
    if (depth > MAX_YAML_DEPTH) {
      throw invalid(field + " 嵌套层级过深");
    }
  }

  private static PersonaException invalid(String message) {
    return new PersonaException(PersonaErrorCode.INVALID_PERSONA_DEFINITION, message);
  }

  private record ParsedMarkdown(String frontmatter, String body) {}

  private record Traversal(Object value, int depth, boolean leaving) {}
}
