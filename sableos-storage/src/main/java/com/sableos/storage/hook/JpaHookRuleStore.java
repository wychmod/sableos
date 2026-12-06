package com.sableos.storage.hook;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.hook.HookActionType;
import com.sableos.core.hook.HookPoint;
import com.sableos.core.hook.HookRule;
import com.sableos.core.hook.HookRuleStore;
import com.sableos.core.hook.HookScope;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link HookRuleStore} 的 JPA 实现（029）。
 *
 * <p>JSON 列以 TEXT 原样存取：{@code scope_profiles_json} / {@code scope_tools_json} / {@code
 * allowed_input_fields_json} 是字符串数组，{@code action_config_json} 是对象。序列化失败一律中断保存；
 * 反序列化失败直接抛错而不是降级为空集合——空集合在 {@link HookScope} 语义里表示「匹配全部」，静默降级会放大规则适用范围，属于安全红线。
 */
public class JpaHookRuleStore implements HookRuleStore {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {};

  private static final TypeReference<Map<String, Object>> OBJECT_MAP = new TypeReference<>() {};

  private final HookRuleRepository repository;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：repository 是注入的 Spring Data 协作者，本类不暴露它也不返回其内部集合。"
              + "撤销条件：新增暴露该字段的 getter 或 public 字段。")
  public JpaHookRuleStore(HookRuleRepository repository) {
    this.repository = Objects.requireNonNull(repository, "repository 不能为空");
  }

  @Override
  @Transactional(readOnly = true)
  public List<HookRule> listAll() {
    return repository.findAllByOrderByPriorityAscCreatedAtAscIdAsc().stream()
        .map(JpaHookRuleStore::toDomain)
        .toList();
  }

  @Override
  @Transactional(readOnly = true)
  public List<HookRule> listEnabled() {
    return repository.findByEnabledTrueOrderByPriorityAscCreatedAtAscIdAsc().stream()
        .map(JpaHookRuleStore::toDomain)
        .toList();
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<HookRule> findById(String hookId) {
    return repository.findById(hookId).map(JpaHookRuleStore::toDomain);
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<HookRule> findByName(String name) {
    return repository.findByName(name).map(JpaHookRuleStore::toDomain);
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public HookRule save(HookRule rule) {
    Objects.requireNonNull(rule, "rule 不能为空");
    HookRuleEntity entity = repository.findById(rule.id()).orElseGet(HookRuleEntity::new);
    entity.setId(rule.id());
    entity.setName(rule.name());
    entity.setDescription(rule.description());
    entity.setHookPoint(rule.hookPoint().name());
    entity.setPriority(rule.priority());
    entity.setEnabled(rule.enabled());
    HookScope scope = rule.scope() == null ? HookScope.ALL : rule.scope();
    entity.setScopeProfilesJson(writeList(scope.profileNames()));
    entity.setScopeToolsJson(writeList(scope.toolNames()));
    entity.setAllowedInputFieldsJson(writeList(rule.allowedInputFields()));
    entity.setActionType(rule.actionType().name());
    entity.setActionConfigJson(writeMap(rule.actionConfig()));
    entity.setAllowExternalSideEffect(rule.allowExternalSideEffect());
    entity.setTimeoutMs(rule.timeoutMs());
    entity.setCreatedBy(rule.createdBy());
    entity.setUpdatedBy(rule.updatedBy());
    entity.setCreatedAt(rule.createdAt());
    entity.setUpdatedAt(rule.updatedAt());
    return toDomain(repository.saveAndFlush(entity));
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public boolean deleteById(String hookId) {
    if (!repository.existsById(hookId)) {
      return false;
    }
    repository.deleteById(hookId);
    return true;
  }

  @Override
  @Transactional(readOnly = true)
  public long countEnabledByHookPoint(HookPoint hookPoint) {
    Objects.requireNonNull(hookPoint, "hookPoint 不能为空");
    return repository.countByHookPointAndEnabledTrue(hookPoint.name());
  }

  private static HookRule toDomain(HookRuleEntity entity) {
    return new HookRule(
        entity.getId(),
        entity.getName(),
        entity.getDescription(),
        HookPoint.valueOf(entity.getHookPoint()),
        entity.getPriority(),
        entity.isEnabled(),
        new HookScope(
            readList(entity.getId(), "scope_profiles_json", entity.getScopeProfilesJson()),
            readList(entity.getId(), "scope_tools_json", entity.getScopeToolsJson())),
        readList(entity.getId(), "allowed_input_fields_json", entity.getAllowedInputFieldsJson()),
        HookActionType.valueOf(entity.getActionType()),
        readMap(entity.getId(), entity.getActionConfigJson()),
        entity.isAllowExternalSideEffect(),
        entity.getTimeoutMs(),
        entity.getCreatedBy(),
        entity.getUpdatedBy(),
        entity.getCreatedAt(),
        entity.getUpdatedAt());
  }

  private static String writeList(List<String> values) {
    try {
      return MAPPER.writeValueAsString(values == null ? List.of() : values);
    } catch (JsonProcessingException e) {
      throw new IllegalArgumentException("Hook 规则 JSON 数组无法序列化", e);
    }
  }

  private static String writeMap(Map<String, Object> values) {
    try {
      return MAPPER.writeValueAsString(values == null ? Map.of() : values);
    } catch (JsonProcessingException e) {
      throw new IllegalArgumentException("Hook 规则动作配置无法序列化", e);
    }
  }

  private static List<String> readList(String hookId, String column, String json) {
    if (json == null || json.isBlank()) {
      return List.of();
    }
    try {
      List<String> values = MAPPER.readValue(json, STRING_LIST);
      return values == null ? List.of() : List.copyOf(values);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("hook_rules." + column + " 无法解析：id=" + safe(hookId), e);
    }
  }

  private static Map<String, Object> readMap(String hookId, String json) {
    if (json == null || json.isBlank()) {
      return Map.of();
    }
    try {
      Map<String, Object> values = MAPPER.readValue(json, OBJECT_MAP);
      return values == null ? Map.of() : Map.copyOf(values);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("hook_rules.action_config_json 无法解析：id=" + safe(hookId), e);
    }
  }

  private static String safe(String value) {
    return value == null ? "" : value.replaceAll("[\r\n]", "_");
  }
}
