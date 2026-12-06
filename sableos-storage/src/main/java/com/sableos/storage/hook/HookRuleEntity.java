package com.sableos.storage.hook;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * {@code hook_rules} 表的 JPA 映射（029，Flyway V17）。
 *
 * <p>表结构的唯一权威是 Flyway 双轨迁移脚本，本类只做映射，禁用 ddl-auto 改结构。 JSON 列（{@code scope_profiles_json} / {@code
 * scope_tools_json} / {@code allowed_input_fields_json} / {@code action_config_json}）以 TEXT 原样存取，
 * 序列化与反序列化由 {@link JpaHookRuleStore} 负责。
 */
@Entity
@Table(name = "hook_rules")
public class HookRuleEntity {

  @Id
  @Column(name = "id", nullable = false, length = 64)
  private String id;

  @Column(name = "name", nullable = false, length = 128)
  private String name;

  @Column(name = "description")
  private String description;

  @Column(name = "hook_point", nullable = false, length = 32)
  private String hookPoint;

  @Column(name = "priority", nullable = false)
  private int priority;

  @Column(name = "enabled", nullable = false)
  private boolean enabled;

  @Column(name = "scope_profiles_json", nullable = false)
  private String scopeProfilesJson;

  @Column(name = "scope_tools_json", nullable = false)
  private String scopeToolsJson;

  @Column(name = "allowed_input_fields_json", nullable = false)
  private String allowedInputFieldsJson;

  @Column(name = "action_type", nullable = false, length = 32)
  private String actionType;

  @Column(name = "action_config_json", nullable = false)
  private String actionConfigJson;

  @Column(name = "allow_external_side_effect", nullable = false)
  private boolean allowExternalSideEffect;

  @Column(name = "timeout_ms", nullable = false)
  private int timeoutMs;

  @Column(name = "created_by", nullable = false, length = 128)
  private String createdBy;

  @Column(name = "updated_by", nullable = false, length = 128)
  private String updatedBy;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  /** JPA 要求的无参构造。 */
  protected HookRuleEntity() {}

  public String getId() {
    return id;
  }

  public void setId(String id) {
    this.id = id;
  }

  public String getName() {
    return name;
  }

  public void setName(String name) {
    this.name = name;
  }

  public String getDescription() {
    return description;
  }

  public void setDescription(String description) {
    this.description = description;
  }

  public String getHookPoint() {
    return hookPoint;
  }

  public void setHookPoint(String hookPoint) {
    this.hookPoint = hookPoint;
  }

  public int getPriority() {
    return priority;
  }

  public void setPriority(int priority) {
    this.priority = priority;
  }

  public boolean isEnabled() {
    return enabled;
  }

  public void setEnabled(boolean enabled) {
    this.enabled = enabled;
  }

  public String getScopeProfilesJson() {
    return scopeProfilesJson;
  }

  public void setScopeProfilesJson(String scopeProfilesJson) {
    this.scopeProfilesJson = scopeProfilesJson;
  }

  public String getScopeToolsJson() {
    return scopeToolsJson;
  }

  public void setScopeToolsJson(String scopeToolsJson) {
    this.scopeToolsJson = scopeToolsJson;
  }

  public String getAllowedInputFieldsJson() {
    return allowedInputFieldsJson;
  }

  public void setAllowedInputFieldsJson(String allowedInputFieldsJson) {
    this.allowedInputFieldsJson = allowedInputFieldsJson;
  }

  public String getActionType() {
    return actionType;
  }

  public void setActionType(String actionType) {
    this.actionType = actionType;
  }

  public String getActionConfigJson() {
    return actionConfigJson;
  }

  public void setActionConfigJson(String actionConfigJson) {
    this.actionConfigJson = actionConfigJson;
  }

  public boolean isAllowExternalSideEffect() {
    return allowExternalSideEffect;
  }

  public void setAllowExternalSideEffect(boolean allowExternalSideEffect) {
    this.allowExternalSideEffect = allowExternalSideEffect;
  }

  public int getTimeoutMs() {
    return timeoutMs;
  }

  public void setTimeoutMs(int timeoutMs) {
    this.timeoutMs = timeoutMs;
  }

  public String getCreatedBy() {
    return createdBy;
  }

  public void setCreatedBy(String createdBy) {
    this.createdBy = createdBy;
  }

  public String getUpdatedBy() {
    return updatedBy;
  }

  public void setUpdatedBy(String updatedBy) {
    this.updatedBy = updatedBy;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public void setCreatedAt(Instant createdAt) {
    this.createdAt = createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }

  public void setUpdatedAt(Instant updatedAt) {
    this.updatedAt = updatedAt;
  }
}
