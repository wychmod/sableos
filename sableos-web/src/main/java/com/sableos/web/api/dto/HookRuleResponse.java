package com.sableos.web.api.dto;

import com.sableos.core.hook.HookActionType;
import com.sableos.core.hook.HookPoint;
import com.sableos.core.hook.HookRule;
import com.sableos.core.hook.HookScope;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Hook 规则响应视图（029）。
 *
 * <p>字段白名单：{@code actionConfig} 只输出各动作类型声明过的键，其余键（可能含误配的密钥）一律丢弃； 所有动态字符串统一做 CRLF 净化后再输出。
 */
public record HookRuleResponse(
    String id,
    String name,
    String description,
    HookPoint hookPoint,
    int priority,
    boolean enabled,
    HookScope scope,
    List<String> allowedInputFields,
    HookActionType actionType,
    Map<String, Object> actionConfig,
    boolean allowExternalSideEffect,
    int timeoutMs,
    String createdBy,
    String updatedBy,
    String createdAt,
    String updatedAt) {

  public HookRuleResponse {
    scope = scope == null ? HookScope.ALL : new HookScope(scope.profileNames(), scope.toolNames());
    allowedInputFields = allowedInputFields == null ? List.of() : List.copyOf(allowedInputFields);
    actionConfig = actionConfig == null ? Map.of() : Map.copyOf(actionConfig);
  }

  private static final Set<String> RULE_VALIDATE_KEYS =
      Set.of(
          "requiredFields",
          "forbiddenFields",
          "fieldAllowlist",
          "fieldDenylist",
          "argumentRegexAllow",
          "argumentRegexDeny",
          "maxArgumentChars",
          "denyMessage",
          "defaultDecision");

  private static final Set<String> AUDIT_LOG_KEYS = Set.of("loggerCategory", "level", "tag");

  private static final Set<String> NOTIFY_CHANNEL_KEYS =
      Set.of("channelName", "onlyOnFailure", "titlePrefix");

  /** 从领域记录投影为安全响应视图。 */
  public static HookRuleResponse from(HookRule rule) {
    return new HookRuleResponse(
        clean(rule.id()),
        clean(rule.name()),
        clean(rule.description()),
        rule.hookPoint(),
        rule.priority(),
        rule.enabled(),
        safeScope(rule.scope()),
        safeStrings(rule.allowedInputFields()),
        rule.actionType(),
        safeConfig(rule.actionType(), rule.actionConfig()),
        rule.allowExternalSideEffect(),
        rule.timeoutMs(),
        clean(rule.createdBy()),
        clean(rule.updatedBy()),
        text(rule.createdAt()),
        text(rule.updatedAt()));
  }

  private static HookScope safeScope(HookScope scope) {
    if (scope == null) {
      return HookScope.ALL;
    }
    return new HookScope(safeStrings(scope.profileNames()), safeStrings(scope.toolNames()));
  }

  private static List<String> safeStrings(List<String> values) {
    if (values == null) {
      return List.of();
    }
    List<String> sanitized = new ArrayList<>(values.size());
    for (String value : values) {
      sanitized.add(clean(value));
    }
    return List.copyOf(sanitized);
  }

  private static Map<String, Object> safeConfig(
      HookActionType actionType, Map<String, Object> config) {
    if (config == null || config.isEmpty() || actionType == null) {
      return Map.of();
    }
    Set<String> allowed = allowedKeys(actionType);
    Map<String, Object> sanitized = new LinkedHashMap<>();
    for (Map.Entry<String, Object> entry : config.entrySet()) {
      if (allowed.contains(entry.getKey()) && entry.getValue() != null) {
        sanitized.put(entry.getKey(), safeValue(entry.getValue()));
      }
    }
    return sanitized;
  }

  private static Set<String> allowedKeys(HookActionType actionType) {
    switch (actionType) {
      case RULE_VALIDATE:
        return RULE_VALIDATE_KEYS;
      case AUDIT_LOG:
        return AUDIT_LOG_KEYS;
      case NOTIFY_CHANNEL:
        return NOTIFY_CHANNEL_KEYS;
      default:
        return Set.of();
    }
  }

  private static Object safeValue(Object value) {
    if (value instanceof String text) {
      return clean(text);
    }
    if (value instanceof Map<?, ?> map) {
      Map<String, Object> sanitized = new LinkedHashMap<>();
      for (Map.Entry<?, ?> entry : map.entrySet()) {
        sanitized.put(clean(String.valueOf(entry.getKey())), safeValue(entry.getValue()));
      }
      return sanitized;
    }
    if (value instanceof List<?> list) {
      List<Object> sanitized = new ArrayList<>(list.size());
      for (Object item : list) {
        sanitized.add(safeValue(item));
      }
      return sanitized;
    }
    return value;
  }

  private static String text(Instant instant) {
    return instant == null ? null : instant.toString();
  }

  /** CRLF 净化（保持 replaceAll 字面形态，findsecbugs 只认这种写法）。 */
  private static String clean(String value) {
    return value == null ? null : value.replaceAll("[\r\n]", "_");
  }
}
