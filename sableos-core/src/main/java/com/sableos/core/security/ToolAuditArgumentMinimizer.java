package com.sableos.core.security;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.interaction.CompositeTargetVersionResolver;
import com.sableos.core.knowledge.KnowledgeHashes;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 工具审计入库前的参数最小化（048）。
 *
 * <p>{@code tool_invocations.input_json} 的语义从「模型入参原文」收紧为「按工具白名单最小化后的参数摘要」：文件正文、
 * 替换文本与凭据原值一律不入库，只保留对账所需的目标路径、参数指纹与操作摘要。
 *
 * <p><b>为什么是白名单而不是启发式</b>：「删掉看起来像正文的字段」会把没预料到的键漏进库；白名单保证「没登记的字段
 * 一定不留」，未登记的工具更退到只留键名（fail-closed）。规则属于安全不变量，因此写在代码里、不开放配置。
 *
 * <p><b>{@code paramsHash} 必须按原文算</b>：022 审批绑定的是模型给出的原始入参 （{@link
 * CompositeTargetVersionResolver#paramsHash}），审计侧用同一算法、同一输入才能证明「审批参数 == 审计参数」。
 *
 * <p>本类无状态、无 IO、线程安全；{@code ObjectMapper} 是线程安全的只读实例，实例可以复用。
 *
 * @see SensitiveDataSanitizer 保留字段值的第二道擦除
 */
public final class ToolAuditArgumentMinimizer {

  /** 未登记工具的动作名。 */
  private static final String DEFAULT_OPERATION = "unknown";

  /** 非法 JSON 入参的占位动作名：保留「确实发生过一次非法入参」这一事实，但不落原文。 */
  private static final String UNPARSED = "unparsed";

  private static final String FIELD_TOOL_NAME = "toolName";
  private static final String FIELD_PARAMS_HASH = "paramsHash";
  private static final String FIELD_OPERATION = "operation";
  private static final String FIELD_REDACTED_KEYS = "redactedKeys";
  private static final String FIELD_ARGUMENT_KEYS = "argumentKeys";
  private static final String FIELD_MINIMIZED = "minimized";

  /** {@code multi_edit.edits[*]} 的布尔标志字段（049 / 048 N-5）：只保留它，正文仍隐藏。 */
  private static final String REPLACE_ALL_FIELD = "replaceAll";

  /** argv 单条参数的上限：摘要是给人看的，不是原文回放。 */
  private static final int MAX_ARGV_ITEM_CHARS = 200;

  private static final ObjectMapper MAPPER = new ObjectMapper();

  /**
   * 凭据类键名的识别词（小写子串匹配）。命中即按「值必须隐藏」处理——即便它出现在白名单里，也只进 {@code redactedKeys}。
   *
   * <p>词表与 029 {@code HookContextProjector} 的敏感关键字同源，但这里只用于**键名**判定；值本身的擦除由 {@link
   * SensitiveDataSanitizer} 的正则负责。两者分工：本表决定「这个键根本不该留值」， {@link SensitiveDataSanitizer}
   * 决定「留下来的文本里是否还藏着秘密」。
   */
  private static final List<String> CREDENTIAL_KEYWORDS =
      List.of(
          "secret",
          "token",
          "password",
          "passwd",
          "pwd",
          "apikey",
          "api_key",
          "api-key",
          "authorization",
          "auth",
          "cookie",
          "credential",
          "private_key",
          "private-key",
          "access_key",
          "access-key",
          "bearer");

  /** 工具名 → 保留规则。不可变；新增内置工具必须在此登记，否则退到保守默认。 */
  private static final Map<String, Rule> RULES = buildRules();

  private final SensitiveDataSanitizer sanitizer;

  /** 无配置密钥的实例（既有单测 / 轻量上下文）。 */
  public ToolAuditArgumentMinimizer() {
    this(new SensitiveDataSanitizer(List.of()));
  }

  public ToolAuditArgumentMinimizer(SensitiveDataSanitizer sanitizer) {
    this.sanitizer = sanitizer == null ? new SensitiveDataSanitizer(List.of()) : sanitizer;
  }

  /**
   * 最小化一次工具调用的入参。
   *
   * @param toolName 工具名（模型给出，未登记时走保守默认）
   * @param rawArgumentsJson 模型给出的原始参数 JSON；{@code null} 表示该次调用没有入参（审计保持 {@code null}）
   * @return 最小化后的固定形状 JSON；{@code null} 入参返回 {@code null}
   */
  public String minimize(String toolName, String rawArgumentsJson) {
    if (rawArgumentsJson == null) {
      return null;
    }
    String name = toolName == null ? "" : toolName;
    String trimmed = rawArgumentsJson.trim();
    if (trimmed.isEmpty()) {
      // 空白入参等价于空对象（与 ToolExecutor.parseArguments 同口径），哈希也按空对象算。
      return render(name, trimmed, MAPPER.createObjectNode(), RULES.get(name));
    }
    JsonNode node;
    try {
      node = MAPPER.readTree(trimmed);
    } catch (JsonProcessingException malformed) {
      return unparsed(name, rawArgumentsJson);
    }
    if (node == null || !node.isObject()) {
      return unparsed(name, rawArgumentsJson);
    }
    return render(name, trimmed, node, RULES.get(name));
  }

  /** 该工具是否已有显式白名单规则（供测试与诊断判定「有没有登记」）。 */
  public static boolean hasExplicitRule(String toolName) {
    return toolName != null && RULES.containsKey(toolName);
  }

  /** 已登记规则的键集（只读副本），供「全部内置工具都已登记」这类完整性用例使用。 */
  public static Set<String> registeredToolNames() {
    return Set.copyOf(RULES.keySet());
  }

  /**
   * 判断一行的 {@code input_json} 是否已是最小化形态。
   *
   * <p>读取侧判定「新旧形状」的唯一依据：本规格之后写入的行带 {@code "minimized": true}；历史行没有这个键。 不用时间戳或行号猜——PG
   * 回放时环境时钟不同，猜就会错。
   *
   * <p>判定要求 {@code minimized} / {@code paramsHash} / {@code operation} 三键齐全，而不是只看 {@code
   * minimized}：历史行的内容就是模型原始入参，模型完全可以自己写出 {@code {"minimized": true}}；只认单键会让读取侧 把那段原始入参当摘要回显出去。
   *
   * <p><b>这三键只是把门槛抬高，不是完整性校验</b>（049 / N-6）：三个键全部来自模型原始入参的同一次最小化输出，没有
   * MAC、没有服务端版本签名，也没有「这一行确实由本进程写过」的密码学证据。因此它能挡住「历史明文行恰好长得像摘要」的
   * 误判，<b>挡不住</b>有写库权限的一方伪造出一行三键齐全的摘要。要真正回答「这行没被篡改」需要签名链或 append-only 外部账本，属扩展阶段，不在本规格范围。
   *
   * @param inputJson 库里的 {@code input_json}
   * @return 是本次改动后写入的最小化形状返回 true
   */
  public static boolean isMinimized(String inputJson) {
    if (inputJson == null || inputJson.isBlank()) {
      return false;
    }
    try {
      JsonNode node = MAPPER.readTree(inputJson);
      if (node == null || !node.isObject()) {
        return false;
      }
      // 只认完整的「三键齐全」形态，而不是单个 minimized:true。历史行若恰好由模型伪造出
      // {"minimized":true}，单键判定会让读取侧把原始入参当成摘要回显出去（fail-open）。
      return node.path(FIELD_MINIMIZED).asBoolean(false)
          && node.path(FIELD_PARAMS_HASH).isTextual()
          && !node.path(FIELD_PARAMS_HASH).asText().isBlank()
          && node.path(FIELD_OPERATION).isTextual()
          && !node.path(FIELD_OPERATION).asText().isBlank();
    } catch (JsonProcessingException ignored) {
      return false;
    }
  }

  private String unparsed(String toolName, String rawArgumentsJson) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put(FIELD_TOOL_NAME, sanitizer.sanitize(toolName).text());
    out.put(
        FIELD_PARAMS_HASH, CompositeTargetVersionResolver.paramsHash(toolName, rawArgumentsJson));
    out.put(FIELD_OPERATION, UNPARSED);
    out.put(FIELD_REDACTED_KEYS, List.of());
    out.put(FIELD_MINIMIZED, true);
    return toJson(out);
  }

  private String render(String toolName, String rawArgumentsJson, JsonNode args, Rule rule) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put(FIELD_TOOL_NAME, sanitizer.sanitize(toolName).text());
    out.put(
        FIELD_PARAMS_HASH, CompositeTargetVersionResolver.paramsHash(toolName, rawArgumentsJson));

    Set<String> redactedKeys = new LinkedHashSet<>();
    if (rule == null) {
      out.put(FIELD_OPERATION, DEFAULT_OPERATION);
      out.put(FIELD_ARGUMENT_KEYS, sanitizedKeys(args));
    } else {
      out.put(FIELD_OPERATION, rule.operation());
      for (FieldSpec spec : rule.retainedFields()) {
        putRetainedField(out, args, spec, redactedKeys);
      }
      for (CountSpec spec : rule.counts()) {
        putCount(out, args, spec, redactedKeys);
      }
    }
    // 凭据类键无论是否在白名单里都只记「值已隐藏」——白名单之外的 `authorization` / `apiKey` 不能因为
    // 「本来就没打算保留」而静默消失，读审计的人需要知道这里曾有一个凭据字段。
    collectCredentialKeys(args, redactedKeys);
    out.put(FIELD_REDACTED_KEYS, List.copyOf(redactedKeys));
    out.put(FIELD_MINIMIZED, true);
    return toJson(out);
  }

  private void collectCredentialKeys(JsonNode args, Set<String> redactedKeys) {
    Iterator<String> names = args.fieldNames();
    while (names.hasNext()) {
      String name = names.next();
      if (isCredentialKey(name)) {
        redactedKeys.add(sanitizer.sanitize(name).text());
      }
    }
  }

  private void putRetainedField(
      Map<String, Object> out, JsonNode args, FieldSpec spec, Set<String> redactedKeys) {
    JsonNode value = args.get(spec.field());
    if (value == null || value.isNull()) {
      return;
    }
    if (isCredentialKey(spec.field())) {
      // 凭据类键无论值是什么都只记键名。
      redactedKeys.add(spec.field());
      return;
    }
    // 用 if/else 而不是 switch：PMD 6.55 按 17 级解析，箭头式 switch 会被报「缺少 default」
    // （SwitchStatementRule），而这里三个分支已穷尽枚举，加 default 反而是死代码。
    if (spec.mode() == FieldMode.STRING_LIST) {
      putStringList(out, value, spec, redactedKeys);
      return;
    }
    if (!value.isValueNode()) {
      // 白名单声明为标量却给了对象 / 数组：不猜结构，记为被隐藏，而不是把子树整个写进去。
      redactedKeys.add(spec.field());
      return;
    }
    if (spec.mode() == FieldMode.STRIP_QUERY) {
      out.put(spec.field(), sanitizer.sanitize(stripQuery(value.asText(""))).text());
      return;
    }
    if (spec.mode() == FieldMode.INTEGER) {
      if (value.isIntegralNumber() && value.canConvertToInt()) {
        out.put(spec.field(), value.intValue());
      } else {
        redactedKeys.add(spec.field());
      }
      return;
    }
    out.put(spec.field(), sanitizer.sanitize(value.asText("")).text());
  }

  private void putStringList(
      Map<String, Object> out, JsonNode value, FieldSpec spec, Set<String> redactedKeys) {
    if (!value.isArray()) {
      redactedKeys.add(spec.field());
      return;
    }
    List<String> items = new ArrayList<>(value.size());
    for (JsonNode item : value) {
      if (!item.isValueNode()) {
        // 数组里出现非标量：整条按隐藏处理，不发散猜测。
        redactedKeys.add(spec.field());
        return;
      }
      items.add(sanitizer.sanitize(limit(item.asText(""), MAX_ARGV_ITEM_CHARS)).text());
    }
    out.put(spec.field(), items);
  }

  /** 计数 / 布尔标志摘要：{@code *Count} 取数组条数，{@code *Chars} 取文本长度，{@code *Flags} 取每条的布尔标志。 */
  private void putCount(
      Map<String, Object> out, JsonNode args, CountSpec spec, Set<String> redactedKeys) {
    JsonNode value = args.get(spec.field());
    if (value == null || value.isNull()) {
      return;
    }
    if (isCredentialKey(spec.field())) {
      // 连长度都可能泄露信息（例如密码长度），只记键名。
      redactedKeys.add(spec.field());
      return;
    }
    if (spec.mode() == CountMode.LENGTH) {
      out.put(spec.outputKey(), value.isValueNode() ? value.asText("").length() : 0);
      return;
    }
    if (spec.mode() == CountMode.HASH) {
      out.put(
          spec.outputKey(), value.isValueNode() ? KnowledgeHashes.sha256Hex(value.asText("")) : "");
      return;
    }
    if (spec.mode() == CountMode.BOOLEAN_FLAGS) {
      out.put(spec.outputKey(), booleanFlags(value));
      return;
    }
    out.put(spec.outputKey(), value.isArray() ? value.size() : 0);
  }

  /**
   * 数组里每条的布尔标志（049 / 048 N-5）：<b>只保留布尔值本身</b>，其它元素一律记 {@code false}。
   *
   * <p>为什么不是「整棵子树照抄」：条目里同时有 {@code oldString} / {@code newString} 正文和 {@code replaceAll} 标志，
   * 照着抄就等于把正文写回审计。这里只允许 {@link JsonNode#isBoolean()} 为真的取值显式保留，其它类型（含缺失）一律折成 {@code false}——与工具侧
   * {@code Boolean.TRUE.equals(edit.replaceAll())} 的判定口径一致。
   *
   * @return 每条的布尔标志列表；入参不是数组时返回空列表（不猜结构）
   */
  private static List<Boolean> booleanFlags(JsonNode value) {
    if (!value.isArray()) {
      return List.of();
    }
    List<Boolean> flags = new ArrayList<>(value.size());
    for (JsonNode item : value) {
      JsonNode flag = item == null ? null : item.get(REPLACE_ALL_FIELD);
      flags.add(flag != null && flag.isBoolean() && flag.booleanValue());
    }
    return List.copyOf(flags);
  }

  private List<String> sanitizedKeys(JsonNode args) {
    List<String> keys = new ArrayList<>();
    Iterator<String> names = args.fieldNames();
    while (names.hasNext()) {
      keys.add(sanitizer.sanitize(names.next()).text());
    }
    return List.copyOf(keys);
  }

  /** 去掉 URL 的 query 与 fragment：query 最常见的用途就是传 token（与 022 {@code stripQuery} 同口径）。 */
  static String stripQuery(String url) {
    if (url == null) {
      return "";
    }
    int cut = url.length();
    int query = url.indexOf('?');
    if (query >= 0) {
      cut = Math.min(cut, query);
    }
    int fragment = url.indexOf('#');
    if (fragment >= 0) {
      cut = Math.min(cut, fragment);
    }
    return url.substring(0, cut);
  }

  private static String limit(String value, int max) {
    return value.length() <= max ? value : value.substring(0, max);
  }

  /** 键名是否属于凭据类：命中即「值必须隐藏」（连长度也不记）。 */
  static boolean isCredentialKey(String field) {
    if (field == null) {
      return false;
    }
    String lowered = field.toLowerCase(Locale.ROOT);
    for (String keyword : CREDENTIAL_KEYWORDS) {
      if (lowered.contains(keyword)) {
        return true;
      }
    }
    return false;
  }

  private static String toJson(Map<String, Object> value) {
    try {
      return MAPPER.writeValueAsString(value);
    } catch (JsonProcessingException e) {
      // 结构全部由本类构造（字符串 / 数字 / 布尔 / 列表），序列化失败属编码错误而不是数据问题。
      throw new IllegalStateException("审计参数摘要序列化失败", e);
    }
  }

  /**
   * 一张白名单规则。
   *
   * @param operation 语义化动作名（{@code write} / {@code replace} / {@code exec} …）
   * @param retainedFields 允许保留的顶层字段（各自按 {@link FieldMode} 处理，且一定再脱敏）
   * @param counts 计数 / 长度摘要字段
   */
  private record Rule(String operation, List<FieldSpec> retainedFields, List<CountSpec> counts) {

    Rule {
      retainedFields = List.copyOf(retainedFields);
      counts = List.copyOf(counts);
    }
  }

  /** 保留字段的取值方式。 */
  private enum FieldMode {
    /** 标量原值（脱敏后保留，截断到摘要上限）。 */
    PLAIN,
    /** 整数标量：保留数字类型，供 topK 一类结构化审计字段使用。 */
    INTEGER,
    /** 标量 URL：先去掉 query / fragment，再脱敏。 */
    STRIP_QUERY,
    /** 标量数组：逐项脱敏保留（如 shell 的 argv）。 */
    STRING_LIST
  }

  /** 计数 / 长度 / 布尔标志字段的取值方式。 */
  private enum CountMode {
    /** 文本字符数。 */
    LENGTH,
    /** 文本 SHA-256（敏感或长文本只保留对账指纹）。 */
    HASH,
    /** 数组条数。 */
    SIZE,
    /** 数组每条的布尔标志（只保留布尔值本身，见 {@link #booleanFlags}）。 */
    BOOLEAN_FLAGS
  }

  private record FieldSpec(String field, FieldMode mode) {}

  private record CountSpec(String field, String outputKey, CountMode mode) {}

  private static Map<String, Rule> buildRules() {
    Map<String, Rule> rules = new TreeMap<>();
    putFileRules(rules);
    putCollaborationRules(rules);
    return Map.copyOf(rules);
  }

  /** 文件与网络类工具：正文 / 替换文本 / query 里的凭据一律隐藏，只留路径与计数。 */
  private static void putFileRules(Map<String, Rule> rules) {
    rules.put(
        "write_file",
        rule("write", List.of(plain("path")), List.of(length("content", "contentChars"))));
    rules.put(
        "edit_file",
        rule("replace", List.of(plain("path")), List.of(length("newString", "newStringChars"))));
    rules.put(
        "multi_edit",
        rule(
            "multi-replace",
            List.of(plain("path")),
            // 049（N-5）：条数 + 每条的 replaceAll 布尔标志，与 048 Clarification 的承诺一致；
            // 正文（oldString / newString）仍一字不留。
            List.of(size("edits", "editCount"), booleanFlags("edits", "replaceAllFlags"))));
    rules.put(
        "read_file",
        rule("read", List.of(plain("path"), plain("offset"), plain("limit")), List.of()));
    rules.put("list_dir", rule("list", List.of(plain("path")), List.of()));
    rules.put("grep", rule("grep", List.of(plain("path"), plain("pattern")), List.of()));
    rules.put("glob", rule("glob", List.of(plain("path"), plain("pattern")), List.of()));
    // shell：argv 是待办点名的操作摘要，但也是最常见的凭据载体 ⇒ 逐项脱敏保留。
    rules.put(
        "shell",
        rule(
            "exec",
            List.of(plain("executable"), stringList("arguments")),
            List.of(size("arguments", "argumentCount"))));
    // HTTP：query 里可能带 token ⇒ 目标字段剥掉 query / fragment 再脱敏。
    rules.put("http_get", rule("http-get", List.of(urlWithoutQuery("url")), List.of()));
    rules.put("web_fetch", rule("web-get", List.of(urlWithoutQuery("url")), List.of()));
    rules.put(
        "http_post",
        rule("http-post", List.of(urlWithoutQuery("url")), List.of(length("body", "bodyChars"))));
    rules.put(
        "notify",
        rule("notify", List.of(plain("channel")), List.of(length("content", "contentChars"))));
  }

  /** 记忆、任务与协作类工具：正文隐藏，留作用域 / 计数。 */
  private static void putCollaborationRules(Map<String, Rule> rules) {
    rules.put(
        "save_memory",
        rule("save-memory", List.of(plain("scope")), List.of(length("content", "contentChars"))));
    rules.put("recall_memory", rule("recall-memory", List.of(plain("keyword")), List.of()));
    rules.put("web_search", rule("web-search", List.of(), List.of(length("query", "queryChars"))));
    // 063：检索问题可能包含企业内部信息；只留可对账指纹，结果侧 hitCount/degraded 由工具输出记录。
    rules.put(
        "retrieve_knowledge",
        rule(
            "retrieve-knowledge",
            List.of(plain("kbId"), integer("topK")),
            List.of(hash("query", "queryHash"))));
    rules.put(
        "ask_user", rule("ask-user", List.of(), List.of(length("question", "questionChars"))));
    rules.put("todo_write", rule("todo-write", List.of(), List.of(size("todos", "todoCount"))));
    rules.put("read_todos", rule("read-todos", List.of(), List.of()));
    rules.put(
        "read_tool_result",
        rule(
            "read-tool-result",
            List.of(plain("refId"), plain("offsetChars"), plain("maxChars")),
            List.of()));
    rules.put("load_skill_body", rule("load-skill", List.of(plain("skillName")), List.of()));
    // 050：包内相对路径本身就是「读了哪个文件」的对账键，按原样保留；不需要长度摘要（路径短且已由 ContextLoader 强校验）。
    rules.put(
        "load_skill_resource",
        rule("load-skill-resource", List.of(plain("skillName"), plain("path")), List.of()));
    rules.put(
        "discover_tools",
        rule("discover-tools", List.of(plain("query"), plain("limit")), List.of()));
    rules.put(
        "delegate_task",
        rule(
            "delegate",
            List.of(plain("targetProfileName")),
            List.of(
                length("taskTitle", "taskTitleChars"), length("taskPrompt", "taskPromptChars"))));
    rules.put(
        "query_work_order", rule("query-work-order", List.of(plain("workOrderId")), List.of()));
    rules.put("team_task_list", rule("team-task-list", List.of(plain("scopeId")), List.of()));
    rules.put(
        "team_task_create",
        rule(
            "team-task-create",
            List.of(plain("scopeId"), plain("scopeType"), plain("taskId")),
            List.of(length("title", "titleChars"))));
    rules.put(
        "team_task_claim",
        rule("team-task-claim", List.of(plain("taskId"), plain("expectedVersion")), List.of()));
    rules.put(
        "team_task_update",
        rule(
            "team-task-update",
            List.of(plain("taskId"), plain("expectedVersion"), plain("status")),
            List.of()));
    // 025 回退审计：入参是自造的 {runId, changeId}，不含凭据、也不是模型入参 ⇒ 显式原样保留。
    rules.put(
        "file_change_rollback",
        rule("rollback", List.of(plain("runId"), plain("changeId")), List.of()));
  }

  private static Rule rule(String operation, List<FieldSpec> retained, List<CountSpec> counts) {
    return new Rule(operation, retained, counts);
  }

  private static FieldSpec plain(String field) {
    return new FieldSpec(field, FieldMode.PLAIN);
  }

  private static FieldSpec integer(String field) {
    return new FieldSpec(field, FieldMode.INTEGER);
  }

  private static FieldSpec urlWithoutQuery(String field) {
    return new FieldSpec(field, FieldMode.STRIP_QUERY);
  }

  private static FieldSpec stringList(String field) {
    return new FieldSpec(field, FieldMode.STRING_LIST);
  }

  private static CountSpec length(String field, String outputKey) {
    return new CountSpec(field, outputKey, CountMode.LENGTH);
  }

  private static CountSpec size(String field, String outputKey) {
    return new CountSpec(field, outputKey, CountMode.SIZE);
  }

  private static CountSpec hash(String field, String outputKey) {
    return new CountSpec(field, outputKey, CountMode.HASH);
  }

  private static CountSpec booleanFlags(String field, String outputKey) {
    return new CountSpec(field, outputKey, CountMode.BOOLEAN_FLAGS);
  }
}
