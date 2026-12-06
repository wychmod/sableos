package com.sableos.core.hook;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * {@code RULE_VALIDATE} 声明式校验处理器（research D-02）。
 *
 * <p>只对已经过 {@link HookContextProjector} 投影与净化的输入求值；支持必填、禁填、字段枚举白/黑名单、
 * 参数正则白/黑名单与参数长度上限。正则长度、条目数与匹配输入均受硬上限约束，防 ReDoS。
 */
public final class RuleValidateHookHandler implements HookActionHandler {

  private static final int MAX_REGEX_LENGTH = 512;
  private static final int MAX_REGEX_ENTRIES = 16;
  private static final String CONFIG_REQUIRED_FIELDS = "requiredFields";
  private static final String CONFIG_FORBIDDEN_FIELDS = "forbiddenFields";
  private static final String CONFIG_FIELD_ALLOWLIST = "fieldAllowlist";
  private static final String CONFIG_FIELD_DENYLIST = "fieldDenylist";
  private static final String CONFIG_REGEX_ALLOW = "argumentRegexAllow";
  private static final String CONFIG_REGEX_DENY = "argumentRegexDeny";
  private static final String CONFIG_MAX_ARGUMENT_CHARS = "maxArgumentChars";
  private static final String CONFIG_DENY_MESSAGE = "denyMessage";
  private static final String CONFIG_DEFAULT_DECISION = "defaultDecision";
  private static final String DECISION_ALLOW = "ALLOW";
  private static final String DECISION_DENY = "DENY";

  private final HookEngineProperties properties;

  public RuleValidateHookHandler(HookEngineProperties properties) {
    this.properties = properties == null ? HookEngineProperties.defaults() : properties;
  }

  @Override
  public HookActionType actionType() {
    return HookActionType.RULE_VALIDATE;
  }

  @Override
  public HandlerOutcome execute(HookRule rule, HookContext context) {
    Validation rules = validation(rule);
    if (!rules.hasCondition()) {
      return defaultOutcome(rules.defaultDecision());
    }
    String failure = firstFailure(rules, context);
    if (failure != null) {
      return deny(rules.denyMessage(), failure);
    }
    return allow("校验通过");
  }

  private HandlerOutcome defaultOutcome(String defaultDecision) {
    if (DECISION_ALLOW.equals(defaultDecision)) {
      return allow("未声明校验条件，按 defaultDecision=ALLOW 放行");
    }
    if (DECISION_DENY.equals(defaultDecision)) {
      return deny("未声明校验条件，按 defaultDecision=DENY 拒绝");
    }
    return deny("规则未声明任何校验条件");
  }

  private String firstFailure(Validation rules, HookContext context) {
    String fieldFailure = fieldFailure(rules, context);
    if (fieldFailure != null) {
      return fieldFailure;
    }
    return regexFailure(rules, context);
  }

  private String fieldFailure(Validation rules, HookContext context) {
    List<String> keys = context == null ? List.of() : context.argumentKeys();
    Map<String, String> projected = context == null ? Map.of() : context.projectedArguments();
    for (String field : rules.requiredFields()) {
      if (!keys.contains(field)) {
        return "缺少必填参数：" + field;
      }
    }
    for (String field : rules.forbiddenFields()) {
      if (keys.contains(field)) {
        return "参数被禁止：" + field;
      }
    }
    for (Map.Entry<String, List<String>> entry : rules.fieldAllowlist().entrySet()) {
      String value = projected.get(entry.getKey());
      if (value != null && !entry.getValue().contains(value)) {
        return "参数取值不在允许范围：" + entry.getKey();
      }
    }
    for (Map.Entry<String, List<String>> entry : rules.fieldDenylist().entrySet()) {
      String value = projected.get(entry.getKey());
      if (value != null && entry.getValue().contains(value)) {
        return "参数取值命中禁止范围：" + entry.getKey();
      }
    }
    if (rules.maxArgumentChars() > 0) {
      for (Map.Entry<String, String> entry : projected.entrySet()) {
        if (entry.getValue() != null && entry.getValue().length() > rules.maxArgumentChars()) {
          return "参数长度超过上限：" + entry.getKey();
        }
      }
    }
    return null;
  }

  private String regexFailure(Validation rules, HookContext context) {
    if (rules.regexAllow().size() + rules.regexDeny().size() > MAX_REGEX_ENTRIES) {
      return "规则配置非法：正则条目数超过上限 " + MAX_REGEX_ENTRIES;
    }
    Map<String, Pattern> allowPatterns = compile(rules.regexAllow());
    Map<String, Pattern> denyPatterns = compile(rules.regexDeny());
    if (allowPatterns == null || denyPatterns == null) {
      return "规则配置非法：正则表达式无法编译或长度超过上限 " + MAX_REGEX_LENGTH;
    }
    Map<String, String> projected = context == null ? Map.of() : context.projectedArguments();
    for (Map.Entry<String, Pattern> entry : allowPatterns.entrySet()) {
      String value = projected.get(entry.getKey());
      if (value != null && !matches(entry.getValue(), value)) {
        return "参数格式不符合允许规则：" + entry.getKey();
      }
    }
    for (Map.Entry<String, Pattern> entry : denyPatterns.entrySet()) {
      String value = projected.get(entry.getKey());
      if (value != null && finds(entry.getValue(), value)) {
        return "参数命中禁止模式：" + entry.getKey();
      }
    }
    return null;
  }

  private HandlerOutcome allow(String reason) {
    return new HandlerOutcome(
        HookDecision.ALLOW, HookExecutionStatus.SUCCEEDED, HookExecutionMode.REAL, reason);
  }

  private HandlerOutcome deny(String reason) {
    return new HandlerOutcome(
        HookDecision.DENY, HookExecutionStatus.DENIED, HookExecutionMode.REAL, reason);
  }

  private static HandlerOutcome deny(String denyMessage, String detail) {
    String reason =
        (denyMessage == null || denyMessage.isBlank()) ? detail : denyMessage + "：" + detail;
    return new HandlerOutcome(
        HookDecision.DENY, HookExecutionStatus.DENIED, HookExecutionMode.REAL, reason);
  }

  private Map<String, Pattern> compile(Map<String, String> expressions) {
    Map<String, Pattern> compiled = new LinkedHashMap<>();
    for (Map.Entry<String, String> entry : expressions.entrySet()) {
      if (entry.getKey() == null || entry.getKey().isBlank()) {
        return null;
      }
      String expression = entry.getValue();
      if (expression == null || expression.length() > MAX_REGEX_LENGTH) {
        return null;
      }
      try {
        compiled.put(entry.getKey(), Pattern.compile(expression));
      } catch (PatternSyntaxException invalid) {
        return null;
      }
    }
    return compiled;
  }

  /** 允许规则要求整值匹配。 */
  private boolean matches(Pattern pattern, String value) {
    return pattern.matcher(interruptible(value)).matches();
  }

  /** 禁止规则命中任一子串即拒绝。 */
  private boolean finds(Pattern pattern, String value) {
    return pattern.matcher(interruptible(value)).find();
  }

  /**
   * 截断到正则输入上限并包装为可中断序列：JDK 正则回溯会持续调用 {@code charAt}， 中断时立即抛出，避免无视 {@code Future.cancel(true)}
   * 导致超时失效。
   */
  private CharSequence interruptible(String value) {
    String limited =
        value.length() > properties.maxRegexInputChars()
            ? value.substring(0, properties.maxRegexInputChars())
            : value;
    return new InterruptibleCharSequence(limited);
  }

  private static Validation validation(HookRule rule) {
    Map<String, Object> config = rule == null ? Map.of() : rule.actionConfig();
    return new Validation(
        stringList(config.get(CONFIG_REQUIRED_FIELDS)),
        stringList(config.get(CONFIG_FORBIDDEN_FIELDS)),
        stringListMap(config.get(CONFIG_FIELD_ALLOWLIST)),
        stringListMap(config.get(CONFIG_FIELD_DENYLIST)),
        stringMap(config.get(CONFIG_REGEX_ALLOW)),
        stringMap(config.get(CONFIG_REGEX_DENY)),
        intValue(config.get(CONFIG_MAX_ARGUMENT_CHARS), 0),
        stringValue(config.get(CONFIG_DENY_MESSAGE)),
        stringValue(config.get(CONFIG_DEFAULT_DECISION)));
  }

  private static List<String> stringList(Object value) {
    if (!(value instanceof Iterable<?> items)) {
      return List.of();
    }
    List<String> result = new ArrayList<>();
    for (Object item : items) {
      if (item != null) {
        result.add(item.toString());
      }
    }
    return result;
  }

  private static Map<String, List<String>> stringListMap(Object value) {
    if (!(value instanceof Map<?, ?> raw)) {
      return Map.of();
    }
    Map<String, List<String>> result = new LinkedHashMap<>();
    for (Map.Entry<?, ?> entry : raw.entrySet()) {
      if (entry.getKey() != null) {
        result.put(entry.getKey().toString(), stringList(entry.getValue()));
      }
    }
    return result;
  }

  private static Map<String, String> stringMap(Object value) {
    if (!(value instanceof Map<?, ?> raw)) {
      return Map.of();
    }
    Map<String, String> result = new LinkedHashMap<>();
    for (Map.Entry<?, ?> entry : raw.entrySet()) {
      if (entry.getKey() != null && entry.getValue() != null) {
        result.put(entry.getKey().toString(), entry.getValue().toString());
      }
    }
    return result;
  }

  private static int intValue(Object value, int fallback) {
    if (value instanceof Number number) {
      return number.intValue();
    }
    if (value instanceof String text) {
      try {
        return Integer.parseInt(text);
      } catch (NumberFormatException ignored) {
        return fallback;
      }
    }
    return fallback;
  }

  private static String stringValue(Object value) {
    return value == null ? null : value.toString();
  }

  private record Validation(
      List<String> requiredFields,
      List<String> forbiddenFields,
      Map<String, List<String>> fieldAllowlist,
      Map<String, List<String>> fieldDenylist,
      Map<String, String> regexAllow,
      Map<String, String> regexDeny,
      int maxArgumentChars,
      String denyMessage,
      String defaultDecision) {

    boolean hasCondition() {
      if (!requiredFields.isEmpty()) {
        return true;
      }
      if (!forbiddenFields.isEmpty()) {
        return true;
      }
      if (!fieldAllowlist.isEmpty()) {
        return true;
      }
      if (!fieldDenylist.isEmpty()) {
        return true;
      }
      if (!regexAllow.isEmpty()) {
        return true;
      }
      if (!regexDeny.isEmpty()) {
        return true;
      }
      return maxArgumentChars > 0;
    }
  }

  /** 可中断 {@link CharSequence}：正则回溯每步检查中断，超时可真正生效。 */
  private static final class InterruptibleCharSequence implements CharSequence {

    private final String delegate;

    private InterruptibleCharSequence(String delegate) {
      this.delegate = delegate;
    }

    @Override
    public int length() {
      checkInterrupted();
      return delegate.length();
    }

    @Override
    public char charAt(int index) {
      checkInterrupted();
      return delegate.charAt(index);
    }

    @Override
    public CharSequence subSequence(int start, int end) {
      checkInterrupted();
      return new InterruptibleCharSequence(delegate.substring(start, end));
    }

    @Override
    public String toString() {
      return delegate;
    }

    private static void checkInterrupted() {
      if (Thread.currentThread().isInterrupted()) {
        throw new IllegalStateException("正则匹配被中断");
      }
    }
  }
}
