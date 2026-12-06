package com.sableos.core.hook;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 不可变 Hook 规则领域记录（data-model §2.1）。
 *
 * @param id 全局唯一规则标识
 * @param name 规则名（唯一）
 * @param description 人类可读说明
 * @param hookPoint 触发节点
 * @param priority 执行权重，值越小越先执行
 * @param enabled 是否参与匹配
 * @param scope 适用范围
 * @param allowedInputFields 允许投影进 {@code HookContext.projectedArguments} 的字段白名单
 * @param actionType 动作类型
 * @param actionConfig 动作专属配置
 * @param allowExternalSideEffect 外部副作用显式确认
 * @param timeoutMs 单次执行超时（毫秒）
 * @param createdBy 创建者可信主体
 * @param updatedBy 最后更新者可信主体
 * @param createdAt 创建时刻
 * @param updatedAt 最后更新时刻
 */
public record HookRule(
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
    Instant createdAt,
    Instant updatedAt) {

  /** 确定性全序比较器：priority ASC → createdAt ASC → id ASC。 */
  public static final Comparator<HookRule> DETERMINISTIC_ORDER =
      Comparator.comparingInt(HookRule::priority)
          .thenComparing(HookRule::createdAt)
          .thenComparing(HookRule::id);

  public HookRule {
    Objects.requireNonNull(id, "id 不能为空");
    Objects.requireNonNull(name, "name 不能为空");
    Objects.requireNonNull(hookPoint, "hookPoint 不能为空");
    Objects.requireNonNull(actionType, "actionType 不能为空");
    Objects.requireNonNull(createdAt, "createdAt 不能为空");
    Objects.requireNonNull(updatedAt, "updatedAt 不能为空");
    scope = (scope == null) ? HookScope.ALL : scope;
    allowedInputFields = (allowedInputFields == null) ? List.of() : List.copyOf(allowedInputFields);
    actionConfig = (actionConfig == null) ? Map.of() : Map.copyOf(actionConfig);
  }

  /** 该规则是否命中给定事件。 */
  public boolean matches(HookPoint point, String profileName, String toolName) {
    return enabled && hookPoint == point && scope.matches(point, profileName, toolName);
  }
}
