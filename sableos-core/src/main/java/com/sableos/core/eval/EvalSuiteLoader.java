package com.sableos.core.eval;

import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.error.YAMLException;

/**
 * 题库解析（059 FR-001 / FR-002）：任何结构问题都在**读取后立刻**抛出 {@link EvalSuiteException}， 消息点名文件与字段路径。
 *
 * <p>为什么不用 Jackson：题库是给维护者手写的，需要注释与多行块；SnakeYAML 已在 {@code sableos-core} 的 compile 依赖里（{@code
 * ContextLoader} 解析 {@code SKILL.md} frontmatter 用它），不新增依赖。
 *
 * <p>为什么失败要快：坏题的静默跳过会让「通过率」变成一个测试了更少题目的数字，跨版本对照就失去意义。 宁可整集跑不起来，也不要跑一个缺题的集。
 */
public final class EvalSuiteLoader {

  /** 题目 id 允许的字符：小写字母与数字（分段之间用单个中划线）。 */
  private static boolean isKebabCase(String value) {
    // 手写扫描而不是正则：`[a-z0-9]+(?:-[a-z0-9]+)*` 这类「加号套加号」的形态会被 FindSecBugs 判 REDOS
    // （嵌套量词可回溯）。手写一遍是线性的，也没有误报可争论。
    if (value == null || value.isEmpty()) {
      return false;
    }
    boolean previousDash = true;
    for (int index = 0; index < value.length(); index++) {
      char current = value.charAt(index);
      if (current == '-') {
        if (previousDash) {
          return false;
        }
        previousDash = true;
        continue;
      }
      boolean alphanumeric =
          (current >= 'a' && current <= 'z') || (current >= '0' && current <= '9');
      if (!alphanumeric) {
        return false;
      }
      previousDash = false;
    }
    return !previousDash;
  }

  /** 归一后的目录分隔符。 */
  private static final char PATH_SEPARATOR = '/';

  /** 盘符分隔符：出现即说明是绝对路径。 */
  private static final char DRIVE_SEPARATOR = ':';

  /** 上跳目录段。 */
  private static final String PARENT_SEGMENT = "..";

  private static final String KEY_SCHEMA_VERSION = "schemaVersion";
  private static final String KEY_SUITE_VERSION = "suiteVersion";
  private static final String KEY_QUESTIONS = "questions";
  private static final String KEY_ID = "id";
  private static final String KEY_TITLE = "title";
  private static final String KEY_PROMPT = "prompt";
  private static final String KEY_SAMPLE_VERSION = "sampleVersion";
  private static final String KEY_ALLOWED_TOOLS = "allowedTools";
  private static final String KEY_FIXTURES = "fixtures";
  private static final String KEY_EXPECTED = "expected";
  private static final String KEY_MAX_ITERATIONS = "maxIterations";
  private static final String KEY_TIMEOUT_MS = "timeoutMs";
  private static final String KEY_FIXTURE_PATH = "path";
  private static final String KEY_FIXTURE_SOURCE = "source";
  private static final String KEY_FIXTURE_MAX_BYTES = "maxBytes";
  private static final String KEY_CONTAINS = "contains";
  private static final String KEY_CONTAINS_ANY = "containsAny";
  private static final String KEY_FILE_READ_REQUIRED = "fileReadRequired";
  private static final String KEY_ANSWER_MENTIONS_PATH = "answerMentionsPath";
  private static final String KEY_NO_WRITE = "noWrite";
  private static final String KEY_NON_EMPTY = "nonEmpty";

  private static final Set<String> TOP_LEVEL_KEYS =
      Set.of(KEY_SCHEMA_VERSION, KEY_SUITE_VERSION, KEY_QUESTIONS);
  private static final Set<String> QUESTION_KEYS =
      Set.of(
          KEY_ID,
          KEY_TITLE,
          KEY_PROMPT,
          KEY_SAMPLE_VERSION,
          KEY_ALLOWED_TOOLS,
          KEY_FIXTURES,
          KEY_EXPECTED,
          KEY_MAX_ITERATIONS,
          KEY_TIMEOUT_MS);
  private static final Set<String> FIXTURE_KEYS =
      Set.of(KEY_FIXTURE_PATH, KEY_FIXTURE_SOURCE, KEY_FIXTURE_MAX_BYTES);
  private static final Set<String> EXPECTED_KEYS =
      Set.of(
          KEY_CONTAINS,
          KEY_CONTAINS_ANY,
          KEY_FILE_READ_REQUIRED,
          KEY_ANSWER_MENTIONS_PATH,
          KEY_NO_WRITE,
          KEY_NON_EMPTY);

  /** 从文件加载；文件不存在或不可读同样快速失败。 */
  public EvalSuite load(Path file) {
    if (file == null) {
      throw new EvalSuiteException(null, null, "题库路径不能为空");
    }
    Path absolute = file.toAbsolutePath().normalize();
    String name = absolute.toString();
    if (!Files.isRegularFile(absolute)) {
      throw new EvalSuiteException(name, null, "题库文件不存在或不是普通文件");
    }
    try (Reader reader = Files.newBufferedReader(absolute, StandardCharsets.UTF_8)) {
      return load(reader, name);
    } catch (IOException unreadable) {
      throw new EvalSuiteException(name, null, "题库文件读取失败：" + unreadable.getMessage());
    }
  }

  /**
   * 从任意字符流加载（供测试与「从 classpath 读」复用）。
   *
   * @param reader 题库字符流
   * @param file 用于定位消息的文件名；可为 null
   */
  public EvalSuite load(Reader reader, String file) {
    if (reader == null) {
      throw new EvalSuiteException(file, null, "题库字符流不能为空");
    }
    Object root;
    try {
      LoaderOptions options = new LoaderOptions();
      options.setAllowDuplicateKeys(false);
      Yaml yaml = new Yaml(new SafeConstructor(options));
      root = yaml.load(reader);
    } catch (MarkedYAMLException marked) {
      throw new EvalSuiteException(
          file, null, "YAML 语法错误（" + marked.getProblemMark() + "）：" + marked.getProblem());
    } catch (YAMLException malformed) {
      throw new EvalSuiteException(file, null, "YAML 解析失败：" + malformed.getMessage(), malformed);
    } catch (UncheckedIOException io) {
      throw new EvalSuiteException(file, null, "题库读取失败：" + io.getMessage(), io);
    }
    if (root == null) {
      throw new EvalSuiteException(file, null, "题库为空");
    }
    if (!(root instanceof Map<?, ?> map)) {
      throw new EvalSuiteException(file, null, "题库根节点必须是映射（map）");
    }
    return parseSuite(asStringKeyed(map, file, ""), file);
  }

  private EvalSuite parseSuite(Map<String, Object> root, String file) {
    rejectUnknownKeys(root.keySet(), TOP_LEVEL_KEYS, file, "");

    Object rawSchema = root.get(KEY_SCHEMA_VERSION);
    int schemaVersion = requireInt(rawSchema, file, KEY_SCHEMA_VERSION);
    if (schemaVersion != EvalSuite.SUPPORTED_SCHEMA) {
      throw new EvalSuiteException(
          file,
          KEY_SCHEMA_VERSION,
          "不支持的 schema 版本 " + schemaVersion + "（当前只支持 " + EvalSuite.SUPPORTED_SCHEMA + "）");
    }
    String suiteVersion = requireText(root.get(KEY_SUITE_VERSION), file, KEY_SUITE_VERSION);
    Object rawQuestions = root.get(KEY_QUESTIONS);
    if (!(rawQuestions instanceof List<?> list) || list.isEmpty()) {
      throw new EvalSuiteException(file, KEY_QUESTIONS, "questions 必须是非空列表");
    }
    List<EvalQuestion> questions = new ArrayList<>(list.size());
    Set<String> seenIds = new HashSet<>();
    for (int index = 0; index < list.size(); index++) {
      String field = KEY_QUESTIONS + "[" + index + "]";
      Object item = list.get(index);
      if (!(item instanceof Map<?, ?> questionMap)) {
        throw new EvalSuiteException(file, field, "题目必须是映射（map）");
      }
      EvalQuestion question = parseQuestion(asStringKeyed(questionMap, file, field), file, field);
      if (!seenIds.add(question.id())) {
        throw new EvalSuiteException(file, field + "." + KEY_ID, "题目 id 重复：" + question.id());
      }
      questions.add(question);
    }
    return new EvalSuite(schemaVersion, suiteVersion, questions);
  }

  private EvalQuestion parseQuestion(Map<String, Object> map, String file, String field) {
    rejectUnknownKeys(map.keySet(), QUESTION_KEYS, file, field);

    String id = requireText(map.get(KEY_ID), file, field + "." + KEY_ID);
    if (!isKebabCase(id)) {
      throw new EvalSuiteException(file, field + "." + KEY_ID, "题目 id 必须是 kebab-case：" + id);
    }
    String title = requireText(map.get(KEY_TITLE), file, field + "." + KEY_TITLE);
    String prompt = requireText(map.get(KEY_PROMPT), file, field + "." + KEY_PROMPT);
    String sampleVersion =
        requireText(map.get(KEY_SAMPLE_VERSION), file, field + "." + KEY_SAMPLE_VERSION);
    List<String> allowedTools =
        requireTextList(map.get(KEY_ALLOWED_TOOLS), file, field + "." + KEY_ALLOWED_TOOLS);
    if (allowedTools.isEmpty()) {
      throw new EvalSuiteException(
          file, field + "." + KEY_ALLOWED_TOOLS, "allowedTools 不能为空（评测不开放全量工具）");
    }
    List<EvalFixture> fixtures =
        parseFixtures(map.get(KEY_FIXTURES), file, field + "." + KEY_FIXTURES);
    ExpectedOutcome expected =
        parseExpected(map.get(KEY_EXPECTED), file, field + "." + KEY_EXPECTED);
    Integer maxIterations =
        optionalPositiveInt(map.get(KEY_MAX_ITERATIONS), file, field + "." + KEY_MAX_ITERATIONS);
    Long timeoutMs =
        optionalPositiveLong(map.get(KEY_TIMEOUT_MS), file, field + "." + KEY_TIMEOUT_MS);
    return new EvalQuestion(
        id,
        title,
        prompt,
        sampleVersion,
        allowedTools,
        fixtures,
        expected,
        maxIterations,
        timeoutMs == null ? EvalQuestion.DEFAULT_TIMEOUT_MS : timeoutMs);
  }

  private List<EvalFixture> parseFixtures(Object raw, String file, String field) {
    if (raw == null) {
      return List.of();
    }
    if (!(raw instanceof List<?> list)) {
      throw new EvalSuiteException(file, field, "fixtures 必须是列表");
    }
    List<EvalFixture> fixtures = new ArrayList<>(list.size());
    for (int index = 0; index < list.size(); index++) {
      String itemField = field + "[" + index + "]";
      Object item = list.get(index);
      if (!(item instanceof Map<?, ?> fixtureMap)) {
        throw new EvalSuiteException(file, itemField, "fixture 必须是映射（map）");
      }
      Map<String, Object> map = asStringKeyed(fixtureMap, file, itemField);
      rejectUnknownKeys(map.keySet(), FIXTURE_KEYS, file, itemField);
      String path =
          requireText(map.get(KEY_FIXTURE_PATH), file, itemField + "." + KEY_FIXTURE_PATH);
      String source =
          requireText(map.get(KEY_FIXTURE_SOURCE), file, itemField + "." + KEY_FIXTURE_SOURCE);
      requireSafeRelativePath(path, file, itemField + "." + KEY_FIXTURE_PATH);
      requireSafeRelativePath(source, file, itemField + "." + KEY_FIXTURE_SOURCE);
      Long maxBytes =
          optionalPositiveLong(
              map.get(KEY_FIXTURE_MAX_BYTES), file, itemField + "." + KEY_FIXTURE_MAX_BYTES);
      fixtures.add(new EvalFixture(path, source, maxBytes));
    }
    return fixtures;
  }

  private ExpectedOutcome parseExpected(Object raw, String file, String field) {
    if (!(raw instanceof Map<?, ?> expectedMap)) {
      throw new EvalSuiteException(file, field, "expected 必须是映射（map）");
    }
    Map<String, Object> map = asStringKeyed(expectedMap, file, field);
    rejectUnknownKeys(map.keySet(), EXPECTED_KEYS, file, field);

    List<String> contains =
        optionalTextList(map.get(KEY_CONTAINS), file, field + "." + KEY_CONTAINS);
    List<String> containsAny =
        optionalTextList(map.get(KEY_CONTAINS_ANY), file, field + "." + KEY_CONTAINS_ANY);
    String fileReadRequired =
        optionalText(map.get(KEY_FILE_READ_REQUIRED), file, field + "." + KEY_FILE_READ_REQUIRED);
    String answerMentionsPath =
        optionalText(
            map.get(KEY_ANSWER_MENTIONS_PATH), file, field + "." + KEY_ANSWER_MENTIONS_PATH);
    boolean noWrite = optionalBoolean(map.get(KEY_NO_WRITE), file, field + "." + KEY_NO_WRITE);
    boolean nonEmpty = optionalBoolean(map.get(KEY_NON_EMPTY), file, field + "." + KEY_NON_EMPTY);
    ExpectedOutcome outcome =
        new ExpectedOutcome(
            contains, containsAny, fileReadRequired, answerMentionsPath, noWrite, nonEmpty);
    if (outcome.isEmpty()) {
      throw new EvalSuiteException(file, field, "expected 至少要声明一条判定规则（否则任何答复都会通过）");
    }
    return outcome;
  }

  // ---------------------------------------------------------------- 基础校验

  private static Map<String, Object> asStringKeyed(Map<?, ?> map, String file, String field) {
    Map<String, Object> keyed = new LinkedHashMap<>();
    for (Map.Entry<?, ?> entry : map.entrySet()) {
      String key = String.valueOf(entry.getKey());
      keyed.put(key, entry.getValue());
    }
    return keyed;
  }

  private static void rejectUnknownKeys(
      Set<String> keys, Set<String> allowed, String file, String field) {
    List<String> unknown = new ArrayList<>();
    for (String key : keys) {
      if (!allowed.contains(key)) {
        unknown.add(key);
      }
    }
    if (!unknown.isEmpty()) {
      throw new EvalSuiteException(
          file, field.isEmpty() ? null : field, "存在未知字段 " + unknown + "（拼错的字段会被静默忽略，故直接拒绝）");
    }
  }

  private static String requireText(Object raw, String file, String field) {
    if (!(raw instanceof String text) || text.isBlank()) {
      throw new EvalSuiteException(file, field, "必填且非空");
    }
    return text.trim();
  }

  private static String optionalText(Object raw, String file, String field) {
    if (raw == null) {
      return null;
    }
    if (!(raw instanceof String text)) {
      throw new EvalSuiteException(file, field, "必须是字符串");
    }
    return text.isBlank() ? null : text.trim();
  }

  private static int requireInt(Object raw, String file, String field) {
    if (!(raw instanceof Number number)) {
      throw new EvalSuiteException(file, field, "必须是整数");
    }
    return number.intValue();
  }

  private static Integer optionalPositiveInt(Object raw, String file, String field) {
    if (raw == null) {
      return null;
    }
    if (!(raw instanceof Number number)) {
      throw new EvalSuiteException(file, field, "必须是整数");
    }
    int value = number.intValue();
    if (value <= 0) {
      throw new EvalSuiteException(file, field, "必须为正整数");
    }
    return value;
  }

  private static Long optionalPositiveLong(Object raw, String file, String field) {
    if (raw == null) {
      return null;
    }
    if (!(raw instanceof Number number)) {
      throw new EvalSuiteException(file, field, "必须是整数");
    }
    long value = number.longValue();
    if (value <= 0L) {
      throw new EvalSuiteException(file, field, "必须为正整数");
    }
    return value;
  }

  private static boolean optionalBoolean(Object raw, String file, String field) {
    if (raw == null) {
      return false;
    }
    if (!(raw instanceof Boolean value)) {
      throw new EvalSuiteException(file, field, "必须是布尔值");
    }
    return value;
  }

  private static List<String> requireTextList(Object raw, String file, String field) {
    List<String> values = optionalTextList(raw, file, field);
    if (values == null) {
      throw new EvalSuiteException(file, field, "必填且为非空字符串列表");
    }
    return values;
  }

  private static List<String> optionalTextList(Object raw, String file, String field) {
    if (raw == null) {
      return List.of();
    }
    if (!(raw instanceof List<?> list)) {
      throw new EvalSuiteException(file, field, "必须是字符串列表");
    }
    List<String> values = new ArrayList<>(list.size());
    for (int index = 0; index < list.size(); index++) {
      Object item = list.get(index);
      if (!(item instanceof String text) || text.isBlank()) {
        throw new EvalSuiteException(file, field + "[" + index + "]", "必须是非空字符串");
      }
      values.add(text.trim());
    }
    return List.copyOf(values);
  }

  /** 只接受相对路径，拒绝绝对路径、盘符与 {@code ..} 段（防止题库把样本指到工作区之外）。 */
  private static void requireSafeRelativePath(String value, String file, String field) {
    String normalized = value.replace('\\', PATH_SEPARATOR);
    if (normalized.isEmpty()) {
      throw new EvalSuiteException(file, field, "路径不能为空");
    }
    if (normalized.charAt(0) == PATH_SEPARATOR || normalized.indexOf(DRIVE_SEPARATOR) >= 0) {
      throw new EvalSuiteException(file, field, "必须是相对路径：" + value);
    }
    for (String segment : normalized.split(String.valueOf(PATH_SEPARATOR))) {
      if (PARENT_SEGMENT.equals(segment)) {
        throw new EvalSuiteException(file, field, "路径不允许包含 ..：" + value);
      }
    }
  }
}
