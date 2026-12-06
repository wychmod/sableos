package com.sableos.web.api;

import com.sableos.core.hook.HookActionType;
import com.sableos.core.hook.HookEngineProperties;
import com.sableos.core.hook.HookExecutionAuditor;
import com.sableos.core.hook.HookExecutionRecord;
import com.sableos.core.hook.HookExecutionStatus;
import com.sableos.core.hook.HookPoint;
import com.sableos.core.hook.HookRule;
import com.sableos.core.hook.HookRuleStore;
import com.sableos.core.hook.HookScope;
import com.sableos.core.hook.LifecycleHookEngine;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunRecord;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalContext;
import com.sableos.core.security.RunAction;
import com.sableos.web.api.dto.CreateHookRuleRequest;
import com.sableos.web.api.dto.HookExecutionResponse;
import com.sableos.web.api.dto.HookRuleResponse;
import com.sableos.web.api.dto.UpdateHookRuleRequest;
import com.sableos.web.common.ApiResponse;
import com.sableos.web.error.ConflictException;
import com.sableos.web.error.ResourceNotFoundException;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 生命周期 Hook 管理门面（029）。
 *
 * <p>薄门面：先 {@link AccessAuthorizer#requireAdmin(Principal)}（401 / 403），再做字段白名单与参数校验（400）、
 * 唯一名冲突（409）、 资源缺失（404）；成功与错误统一 5 字段 {@link ApiResponse} 信封。写操作提交后立即调用 {@link
 * LifecycleHookEngine#reloadRules()}，无需重启即可生效。
 */
@RestController
@Tag(name = "Hooks", description = "生命周期 Hook 规则与运行审计（029）")
@SuppressFBWarnings(
    value = {"SPRING_ENDPOINT", "EI_EXPOSE_REP2"},
    justification =
        "核心阶段 Web 层无认证是既定前提（技术方案 §7.5）；本组端点自身先过 018 "
            + "AccessAuthorizer 的认证与管理权校验（401 / 403），暴露面另由部署方式兜底。"
            + "注入的存储、审计、引擎、授权与运行协调器均为共享协作者，本类不返回它们。")
public class HookApiController {

  private static final Pattern NAME_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");
  private static final Pattern CHANNEL_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");
  private static final Pattern LOGGER_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");
  private static final Pattern TAG_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");

  private static final int MAX_DESCRIPTION_CHARS = 1000;
  private static final int MAX_SCOPE_NAME_CHARS = 128;
  private static final int MAX_PRIORITY = 10000;
  private static final int DEFAULT_PRIORITY = 100;
  private static final int MIN_TIMEOUT_MS = 100;
  private static final int MAX_REGEX_CHARS = 512;
  private static final int MAX_REGEX_ENTRIES = 16;
  private static final int MAX_DENY_MESSAGE_CHARS = 240;
  private static final int MAX_TITLE_PREFIX_CHARS = 64;
  private static final int MAX_NAME_CHARS = 128;

  private static final String LEVEL_INFO = "INFO";
  private static final String LEVEL_WARN = "WARN";

  private static final List<String> SENSITIVE_FIELD_KEYWORDS =
      List.of(
          "secret",
          "token",
          "password",
          "passwd",
          "pwd",
          "apikey",
          "api_key",
          "authorization",
          "auth",
          "cookie",
          "credential",
          "private_key",
          "access_key",
          "bearer");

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

  private final HookRuleStore ruleStore;
  private final HookExecutionAuditor executionAuditor;
  private final LifecycleHookEngine hookEngine;
  private final AccessAuthorizer authorizer;
  private final RunCoordinator runCoordinator;
  private final HookEngineProperties properties;

  /** Spring 装配入口：{@link HookEngineProperties} 缺失时退回契约默认值。 */
  @Autowired
  public HookApiController(
      HookRuleStore ruleStore,
      HookExecutionAuditor executionAuditor,
      LifecycleHookEngine hookEngine,
      AccessAuthorizer authorizer,
      RunCoordinator runCoordinator,
      ObjectProvider<HookEngineProperties> propertiesProvider) {
    this(
        ruleStore,
        executionAuditor,
        hookEngine,
        authorizer,
        runCoordinator,
        propertiesProvider.getIfAvailable(HookEngineProperties::defaults));
  }

  /** 测试与显式装配入口。 */
  HookApiController(
      HookRuleStore ruleStore,
      HookExecutionAuditor executionAuditor,
      LifecycleHookEngine hookEngine,
      AccessAuthorizer authorizer,
      RunCoordinator runCoordinator,
      HookEngineProperties properties) {
    this.ruleStore = ruleStore;
    this.executionAuditor = executionAuditor;
    this.hookEngine = hookEngine;
    this.authorizer = authorizer;
    this.runCoordinator = runCoordinator;
    this.properties = properties == null ? HookEngineProperties.defaults() : properties;
  }

  /** 列出规则（可按节点 / 启停 / Profile / 工具过滤），恒按确定性优先级排序。 */
  @Operation(summary = "列出 Hook 规则")
  @GetMapping("/api/v1/hooks")
  public ApiResponse<List<HookRuleResponse>> list(
      @RequestParam(value = "hookPoint", required = false) HookPoint hookPoint,
      @RequestParam(value = "enabled", required = false) Boolean enabled,
      @RequestParam(value = "profileName", required = false) String profileName,
      @RequestParam(value = "toolName", required = false) String toolName) {
    authorizer.requireAdmin(PrincipalContext.current());
    return ApiResponse.ok(
        ruleStore.listAll().stream()
            .filter(rule -> matches(rule, hookPoint, enabled, profileName, toolName))
            .map(HookRuleResponse::from)
            .toList());
  }

  /** 创建规则；同名 409，写库后立即刷新引擎快照。 */
  @Operation(summary = "创建 Hook 规则")
  @PostMapping("/api/v1/hooks")
  public ApiResponse<HookRuleResponse> create(@RequestBody CreateHookRuleRequest request) {
    Principal principal = authorizer.requireAdmin(PrincipalContext.current());
    HookDraft draft =
        validateDraft(
            request.name(),
            request.description(),
            request.hookPoint(),
            request.priority(),
            request.enabled(),
            request.scope(),
            request.allowedInputFields(),
            request.actionType(),
            request.actionConfig(),
            request.allowExternalSideEffect(),
            request.timeoutMs());
    rejectDuplicateName(draft.name(), null);
    ensureEnabledQuota(draft, null);
    Instant now = Instant.now();
    HookRule rule =
        new HookRule(
            newHookId(),
            draft.name(),
            draft.description(),
            draft.hookPoint(),
            draft.priority(),
            draft.enabled(),
            draft.scope(),
            draft.allowedInputFields(),
            draft.actionType(),
            draft.actionConfig(),
            draft.allowExternalSideEffect(),
            draft.timeoutMs(),
            principal.id(),
            principal.id(),
            now,
            now);
    HookRule saved = ruleStore.save(rule);
    hookEngine.reloadRules();
    return ApiResponse.ok(HookRuleResponse.from(saved));
  }

  /** 获取单条规则；不存在 404。 */
  @Operation(summary = "查看 Hook 规则")
  @GetMapping("/api/v1/hooks/{hookId}")
  public ApiResponse<HookRuleResponse> get(@PathVariable String hookId) {
    authorizer.requireAdmin(PrincipalContext.current());
    return ApiResponse.ok(HookRuleResponse.from(requireRule(hookId)));
  }

  /** 全量更新规则；id / createdBy / createdAt 保持不变，updatedBy 取当前主体。 */
  @Operation(summary = "更新 Hook 规则")
  @PutMapping("/api/v1/hooks/{hookId}")
  public ApiResponse<HookRuleResponse> update(
      @PathVariable String hookId, @RequestBody UpdateHookRuleRequest request) {
    Principal principal = authorizer.requireAdmin(PrincipalContext.current());
    HookRule existing = requireRule(hookId);
    HookDraft draft =
        validateDraft(
            request.name(),
            request.description(),
            request.hookPoint(),
            request.priority(),
            request.enabled(),
            request.scope(),
            request.allowedInputFields(),
            request.actionType(),
            request.actionConfig(),
            request.allowExternalSideEffect(),
            request.timeoutMs());
    rejectDuplicateName(draft.name(), existing.id());
    ensureEnabledQuota(draft, existing);
    HookRule updated =
        new HookRule(
            existing.id(),
            draft.name(),
            draft.description(),
            draft.hookPoint(),
            draft.priority(),
            draft.enabled(),
            draft.scope(),
            draft.allowedInputFields(),
            draft.actionType(),
            draft.actionConfig(),
            draft.allowExternalSideEffect(),
            draft.timeoutMs(),
            existing.createdBy(),
            principal.id(),
            existing.createdAt(),
            Instant.now());
    HookRule saved = ruleStore.save(updated);
    hookEngine.reloadRules();
    return ApiResponse.ok(HookRuleResponse.from(saved));
  }

  /** 删除规则并立即刷新引擎快照；历史 hook_executions 审计记录保留。 */
  @Operation(summary = "删除 Hook 规则")
  @DeleteMapping("/api/v1/hooks/{hookId}")
  public ApiResponse<Void> delete(@PathVariable String hookId) {
    authorizer.requireAdmin(PrincipalContext.current());
    if (!ruleStore.deleteById(hookId)) {
      throw new ResourceNotFoundException("Hook 规则不存在");
    }
    hookEngine.reloadRules();
    return ApiResponse.ok(null);
  }

  /** 查询某次运行的 Hook 审计记录；存在性 404、对象级权限 403。 */
  @Operation(summary = "查看运行的 Hook 审计")
  @GetMapping("/api/v1/runs/{runId}/hooks")
  public ApiResponse<List<HookExecutionResponse>> listRunHooks(
      @PathVariable String runId,
      @RequestParam(value = "hookPoint", required = false) HookPoint hookPoint,
      @RequestParam(value = "toolCallId", required = false) String toolCallId,
      @RequestParam(value = "status", required = false) HookExecutionStatus status) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    RunRecord run =
        runCoordinator.find(runId).orElseThrow(() -> new ResourceNotFoundException("运行不存在"));
    authorizer.requireRunAccess(principal, run, RunAction.READ);
    return ApiResponse.ok(
        executionAuditor.findByRunId(runId).stream()
            .filter(record -> matches(record, hookPoint, toolCallId, status))
            .map(HookExecutionResponse::from)
            .toList());
  }

  private HookRule requireRule(String hookId) {
    return ruleStore
        .findById(hookId)
        .orElseThrow(() -> new ResourceNotFoundException("Hook 规则不存在"));
  }

  private void rejectDuplicateName(String name, String currentId) {
    Optional<HookRule> existing = ruleStore.findByName(name);
    if (existing.isPresent() && !existing.get().id().equals(currentId)) {
      throw new ConflictException("Hook 规则名已存在");
    }
  }

  private void ensureEnabledQuota(HookDraft draft, HookRule existing) {
    if (!draft.enabled()) {
      return;
    }
    boolean movingIntoPoint =
        existing == null || !existing.enabled() || existing.hookPoint() != draft.hookPoint();
    if (!movingIntoPoint) {
      return;
    }
    long enabled = ruleStore.countEnabledByHookPoint(draft.hookPoint());
    if (enabled >= properties.maxRulesPerPoint()) {
      throw new IllegalArgumentException(
          "该 HookPoint 已启用规则数达到上限: " + properties.maxRulesPerPoint());
    }
  }

  private static boolean matches(
      HookRule rule, HookPoint hookPoint, Boolean enabled, String profileName, String toolName) {
    if (hookPoint != null && rule.hookPoint() != hookPoint) {
      return false;
    }
    if (enabled != null && rule.enabled() != enabled) {
      return false;
    }
    if (profileName != null && !profileName.isBlank()) {
      List<String> profiles = rule.scope().profileNames();
      if (!profiles.isEmpty() && !profiles.contains(profileName)) {
        return false;
      }
    }
    if (toolName != null && !toolName.isBlank() && rule.hookPoint() != HookPoint.RUN_END) {
      List<String> tools = rule.scope().toolNames();
      if (!tools.isEmpty() && !tools.contains(toolName)) {
        return false;
      }
    }
    return true;
  }

  private static boolean matches(
      HookExecutionRecord record,
      HookPoint hookPoint,
      String toolCallId,
      HookExecutionStatus status) {
    if (hookPoint != null && record.hookPoint() != hookPoint) {
      return false;
    }
    if (toolCallId != null && !toolCallId.isBlank() && !toolCallId.equals(record.toolCallId())) {
      return false;
    }
    return status == null || record.status() == status;
  }

  private HookDraft validateDraft(
      String name,
      String description,
      HookPoint hookPoint,
      Integer priority,
      Boolean enabled,
      HookScope scope,
      List<String> allowedInputFields,
      HookActionType actionType,
      Map<String, Object> actionConfig,
      Boolean allowExternalSideEffect,
      Integer timeoutMs) {
    String safeName = requireName(name);
    if (hookPoint == null) {
      throw new IllegalArgumentException("hookPoint 不能为空");
    }
    if (actionType == null) {
      throw new IllegalArgumentException("actionType 不能为空");
    }
    requireCombination(hookPoint, actionType);
    int safePriority = priority == null ? DEFAULT_PRIORITY : priority;
    if (safePriority < 0 || safePriority > MAX_PRIORITY) {
      throw new IllegalArgumentException("priority 必须在 [0, 10000] 范围内");
    }
    boolean safeEnabled = enabled == null || enabled;
    boolean sideEffect = Boolean.TRUE.equals(allowExternalSideEffect);
    if (actionType == HookActionType.NOTIFY_CHANNEL && !sideEffect) {
      throw new IllegalArgumentException("外发型通知 Hook 必须显式确认 allowExternalSideEffect=true");
    }
    if (description != null && description.length() > MAX_DESCRIPTION_CHARS) {
      throw new IllegalArgumentException("description 超过 1000 字符");
    }
    List<String> profiles = scopeNames(scope == null ? null : scope.profileNames(), "profileNames");
    List<String> tools = scopeNames(scope == null ? null : scope.toolNames(), "toolNames");
    if (hookPoint == HookPoint.RUN_END && !tools.isEmpty()) {
      throw new IllegalArgumentException("RUN_END 规则的 scope.toolNames 必须为空数组");
    }
    List<String> fields = allowedFields(allowedInputFields);
    int safeTimeout = resolveTimeout(hookPoint, timeoutMs);
    Map<String, Object> config = actionConfig(actionType, actionConfig, fields);
    return new HookDraft(
        safeName,
        description,
        hookPoint,
        safePriority,
        safeEnabled,
        new HookScope(profiles, tools),
        fields,
        actionType,
        config,
        sideEffect,
        safeTimeout);
  }

  private static String requireName(String name) {
    if (name == null || !NAME_PATTERN.matcher(name).matches()) {
      throw new IllegalArgumentException("name 非法：1~128 位，仅允许字母、数字、点、下划线、短横线");
    }
    return name;
  }

  private static void requireCombination(HookPoint hookPoint, HookActionType actionType) {
    if (actionType == HookActionType.RULE_VALIDATE && hookPoint != HookPoint.PRE_TOOL) {
      throw new IllegalArgumentException("RULE_VALIDATE 仅允许 PRE_TOOL");
    }
    if (actionType == HookActionType.NOTIFY_CHANNEL && hookPoint == HookPoint.PRE_TOOL) {
      throw new IllegalArgumentException("NOTIFY_CHANNEL 仅允许 POST_TOOL / RUN_END");
    }
  }

  private static List<String> scopeNames(List<String> values, String field) {
    if (values == null || values.isEmpty()) {
      return List.of();
    }
    List<String> sanitized = new ArrayList<>(values.size());
    for (String value : values) {
      if (value == null || value.isBlank()) {
        throw new IllegalArgumentException(field + " 不能包含空值");
      }
      if (value.length() > MAX_SCOPE_NAME_CHARS) {
        throw new IllegalArgumentException(field + " 单项超过 128 字符");
      }
      if (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) {
        throw new IllegalArgumentException(field + " 不允许换行字符");
      }
      sanitized.add(value);
    }
    return List.copyOf(sanitized);
  }

  private static List<String> allowedFields(List<String> values) {
    if (values == null || values.isEmpty()) {
      return List.of();
    }
    List<String> sanitized = new ArrayList<>(values.size());
    for (String value : values) {
      if (value == null || value.isBlank()) {
        throw new IllegalArgumentException("allowedInputFields 不能包含空值");
      }
      if (value.length() > MAX_NAME_CHARS) {
        throw new IllegalArgumentException("allowedInputFields 单项超过 128 字符");
      }
      if (value.startsWith("_")) {
        throw new IllegalArgumentException("allowedInputFields 不允许以下划线开头的内部键");
      }
      String lowered = value.toLowerCase(Locale.ROOT);
      for (String keyword : SENSITIVE_FIELD_KEYWORDS) {
        if (lowered.contains(keyword)) {
          throw new IllegalArgumentException("allowedInputFields 不允许包含敏感字段名");
        }
      }
      sanitized.add(value);
    }
    return List.copyOf(sanitized);
  }

  private int resolveTimeout(HookPoint hookPoint, Integer timeoutMs) {
    int cap =
        hookPoint == HookPoint.PRE_TOOL
            ? properties.maxPreToolTimeoutMs()
            : properties.maxPostHookTimeoutMs();
    if (timeoutMs == null) {
      return hookPoint == HookPoint.PRE_TOOL
          ? properties.defaultPreToolTimeoutMs()
          : properties.defaultPostHookTimeoutMs();
    }
    if (timeoutMs < MIN_TIMEOUT_MS || timeoutMs > cap) {
      throw new IllegalArgumentException("timeoutMs 必须在 [" + MIN_TIMEOUT_MS + ", " + cap + "] 范围内");
    }
    return timeoutMs;
  }

  private static Map<String, Object> actionConfig(
      HookActionType actionType, Map<String, Object> raw, List<String> allowedInputFields) {
    Map<String, Object> config = raw == null ? Map.of() : raw;
    requireConfigValues(config);
    Set<String> known = knownKeys(actionType);
    for (String key : config.keySet()) {
      if (!known.contains(key)) {
        throw new IllegalArgumentException("actionConfig 含不支持的键: " + safe(key));
      }
    }
    switch (actionType) {
      case RULE_VALIDATE:
        validateRuleValidate(config, allowedInputFields);
        break;
      case AUDIT_LOG:
        validateAuditLog(config);
        break;
      case NOTIFY_CHANNEL:
        validateNotifyChannel(config);
        break;
      default:
        break;
    }
    return new LinkedHashMap<>(config);
  }

  private static Set<String> knownKeys(HookActionType actionType) {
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

  private static void requireConfigValues(Map<String, Object> config) {
    for (Map.Entry<String, Object> entry : config.entrySet()) {
      if (entry.getKey() == null || entry.getKey().isBlank() || entry.getValue() == null) {
        throw new IllegalArgumentException("actionConfig 的键值不能为空");
      }
    }
  }

  private static void validateRuleValidate(
      Map<String, Object> config, List<String> allowedInputFields) {
    List<String> required = textList(config.get("requiredFields"), "requiredFields");
    List<String> forbidden = textList(config.get("forbiddenFields"), "forbiddenFields");
    Map<String, List<String>> allowlist =
        textListMap(config.get("fieldAllowlist"), "fieldAllowlist");
    Map<String, List<String>> denylist = textListMap(config.get("fieldDenylist"), "fieldDenylist");
    Map<String, String> regexAllow =
        textMap(config.get("argumentRegexAllow"), "argumentRegexAllow");
    Map<String, String> regexDeny = textMap(config.get("argumentRegexDeny"), "argumentRegexDeny");
    Integer maxChars = integerValue(config.get("maxArgumentChars"), "maxArgumentChars");
    if (maxChars != null && maxChars < 1) {
      throw new IllegalArgumentException("maxArgumentChars 必须大于 0");
    }
    String denyMessage = textValue(config.get("denyMessage"), "denyMessage");
    if (denyMessage != null && denyMessage.length() > MAX_DENY_MESSAGE_CHARS) {
      throw new IllegalArgumentException("denyMessage 超过 240 字符");
    }
    String defaultDecision = textValue(config.get("defaultDecision"), "defaultDecision");
    if (defaultDecision != null
        && !"ALLOW".equals(defaultDecision)
        && !"DENY".equals(defaultDecision)) {
      throw new IllegalArgumentException("defaultDecision 仅允许 ALLOW 或 DENY");
    }
    requireKnownField(allowlist.keySet(), allowedInputFields, "fieldAllowlist");
    requireKnownField(denylist.keySet(), allowedInputFields, "fieldDenylist");
    requireKnownField(regexAllow.keySet(), allowedInputFields, "argumentRegexAllow");
    requireKnownField(regexDeny.keySet(), allowedInputFields, "argumentRegexDeny");
    if (regexAllow.size() + regexDeny.size() > MAX_REGEX_ENTRIES) {
      throw new IllegalArgumentException("正则条目总数不能超过 16");
    }
    compile(regexAllow);
    compile(regexDeny);
    boolean hasCondition =
        !required.isEmpty()
            || !forbidden.isEmpty()
            || !allowlist.isEmpty()
            || !denylist.isEmpty()
            || !regexAllow.isEmpty()
            || !regexDeny.isEmpty()
            || maxChars != null;
    if (!hasCondition && defaultDecision == null) {
      throw new IllegalArgumentException("RULE_VALIDATE 至少声明一项校验条件，或显式 defaultDecision");
    }
  }

  private static void validateAuditLog(Map<String, Object> config) {
    String loggerCategory = textValue(config.get("loggerCategory"), "loggerCategory");
    if (loggerCategory != null && !LOGGER_PATTERN.matcher(loggerCategory).matches()) {
      throw new IllegalArgumentException("loggerCategory 非法：仅允许字母、数字、点、下划线、短横线");
    }
    String level = textValue(config.get("level"), "level");
    if (level != null && !LEVEL_INFO.equals(level) && !LEVEL_WARN.equals(level)) {
      throw new IllegalArgumentException("level 仅允许 INFO 或 WARN");
    }
    String tag = textValue(config.get("tag"), "tag");
    if (tag != null && !TAG_PATTERN.matcher(tag).matches()) {
      throw new IllegalArgumentException("tag 非法：仅允许字母、数字、点、下划线、短横线");
    }
  }

  private static void validateNotifyChannel(Map<String, Object> config) {
    String channelName = textValue(config.get("channelName"), "channelName");
    if (channelName == null || !CHANNEL_PATTERN.matcher(channelName).matches()) {
      throw new IllegalArgumentException("channelName 必填且仅允许字母、数字、点、下划线、短横线");
    }
    Object onlyOnFailure = config.get("onlyOnFailure");
    if (onlyOnFailure != null && !(onlyOnFailure instanceof Boolean)) {
      throw new IllegalArgumentException("onlyOnFailure 必须是布尔值");
    }
    String titlePrefix = textValue(config.get("titlePrefix"), "titlePrefix");
    if (titlePrefix != null && titlePrefix.length() > MAX_TITLE_PREFIX_CHARS) {
      throw new IllegalArgumentException("titlePrefix 超过 64 字符");
    }
  }

  private static void requireKnownField(
      Set<String> referenced, List<String> allowedInputFields, String configKey) {
    for (String field : referenced) {
      if (!allowedInputFields.contains(field)) {
        throw new IllegalArgumentException(configKey + " 引用的字段必须在 allowedInputFields 中声明");
      }
    }
  }

  private static void compile(Map<String, String> regexes) {
    for (Map.Entry<String, String> entry : regexes.entrySet()) {
      String regex = entry.getValue();
      if (regex.length() > MAX_REGEX_CHARS) {
        throw new IllegalArgumentException("正则长度不能超过 512 字符");
      }
      try {
        Pattern.compile(regex);
      } catch (PatternSyntaxException invalid) {
        throw new IllegalArgumentException("正则语法非法: " + safe(entry.getKey()));
      }
    }
  }

  private static List<String> textList(Object value, String field) {
    if (value == null) {
      return List.of();
    }
    if (!(value instanceof List<?> list)) {
      throw new IllegalArgumentException(field + " 必须是字符串数组");
    }
    List<String> values = new ArrayList<>(list.size());
    for (Object item : list) {
      if (!(item instanceof String text) || text.isBlank()) {
        throw new IllegalArgumentException(field + " 不能包含空值");
      }
      values.add(text);
    }
    return List.copyOf(values);
  }

  private static Map<String, List<String>> textListMap(Object value, String field) {
    if (value == null) {
      return Map.of();
    }
    if (!(value instanceof Map<?, ?> map)) {
      throw new IllegalArgumentException(field + " 必须是对象");
    }
    Map<String, List<String>> values = new LinkedHashMap<>();
    for (Map.Entry<?, ?> entry : map.entrySet()) {
      if (!(entry.getKey() instanceof String key) || key.isBlank()) {
        throw new IllegalArgumentException(field + " 的键不能为空");
      }
      values.put(key, textList(entry.getValue(), field));
    }
    return values;
  }

  private static Map<String, String> textMap(Object value, String field) {
    if (value == null) {
      return Map.of();
    }
    if (!(value instanceof Map<?, ?> map)) {
      throw new IllegalArgumentException(field + " 必须是对象");
    }
    Map<String, String> values = new LinkedHashMap<>();
    for (Map.Entry<?, ?> entry : map.entrySet()) {
      if (!(entry.getKey() instanceof String key) || key.isBlank()) {
        throw new IllegalArgumentException(field + " 的键不能为空");
      }
      if (!(entry.getValue() instanceof String text)) {
        throw new IllegalArgumentException(field + " 的值必须是字符串");
      }
      values.put(key, text);
    }
    return values;
  }

  private static String textValue(Object value, String field) {
    if (value == null) {
      return null;
    }
    if (!(value instanceof String text)) {
      throw new IllegalArgumentException(field + " 必须是字符串");
    }
    return text;
  }

  private static Integer integerValue(Object value, String field) {
    if (value == null) {
      return null;
    }
    if (value instanceof Integer number) {
      return number;
    }
    if (value instanceof Number number) {
      return number.intValue();
    }
    throw new IllegalArgumentException(field + " 必须是整数");
  }

  private static String newHookId() {
    return "hk_" + UUID.randomUUID().toString().replace("-", "");
  }

  private static String safe(String value) {
    return value == null ? "" : value.replaceAll("[\r\n]", "_");
  }

  /** 校验并补默认值后的规则草稿。 */
  private record HookDraft(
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
      int timeoutMs) {}
}
