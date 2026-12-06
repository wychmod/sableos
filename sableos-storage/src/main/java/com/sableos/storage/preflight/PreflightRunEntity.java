package com.sableos.storage.preflight;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.time.Instant;
import org.springframework.data.domain.Persistable;

/**
 * {@code preflight_runs} 表的 JPA 映射（030，Flyway V18）。
 *
 * <p>表结构的唯一权威是 Flyway 双轨迁移脚本，本类只做映射，禁用 ddl-auto 改结构。{@code run_id} 由调用方（018 运行标识）给定， 不是自增主键；{@link
 * #insertAsNew()} 显式声明新增语义，重复主键必须抛错而不是被 merge 成覆盖写。 {@code details_json} 的 序列化与容量上限由 {@link
 * JpaPreflightStore} 负责。
 */
@Entity
@Table(name = "preflight_runs")
public class PreflightRunEntity implements Persistable<String> {

  @Transient private boolean insertPending;

  @Id
  @Column(name = "run_id", nullable = false, length = 64)
  private String runId;

  @Column(name = "config_version", nullable = false, length = 128)
  private String configVersion;

  @Column(name = "config_observed_at", nullable = false)
  private Instant configObservedAt;

  @Column(name = "config_source", nullable = false, length = 32)
  private String configSource;

  @Column(name = "policy_revision", nullable = false, length = 128)
  private String policyRevision;

  @Column(name = "preview_text")
  private String previewText;

  @Column(name = "preview_truncated", nullable = false)
  private boolean previewTruncated;

  @Column(name = "details_json", nullable = false)
  private String detailsJson;

  @Column(name = "test_delivery_status", nullable = false, length = 32)
  private String testDeliveryStatus;

  @Column(name = "test_delivery_call_id", length = 128)
  private String testDeliveryCallId;

  @Column(name = "test_delivery_target_alias", length = 128)
  private String testDeliveryTargetAlias;

  @Column(name = "test_delivery_at")
  private Instant testDeliveryAt;

  @Column(name = "test_delivery_reason")
  private String testDeliveryReason;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  /** JPA 要求的无参构造。 */
  protected PreflightRunEntity() {}

  /** 声明为新增：主键已由运行标识给定，仍必须走 INSERT。 */
  public void insertAsNew() {
    this.insertPending = true;
  }

  @Override
  public String getId() {
    return runId;
  }

  @Override
  public boolean isNew() {
    return insertPending;
  }

  @PostPersist
  @PostLoad
  void clearInsertPending() {
    this.insertPending = false;
  }

  public String getRunId() {
    return runId;
  }

  public void setRunId(String runId) {
    this.runId = runId;
  }

  public String getConfigVersion() {
    return configVersion;
  }

  public void setConfigVersion(String configVersion) {
    this.configVersion = configVersion;
  }

  public Instant getConfigObservedAt() {
    return configObservedAt;
  }

  public void setConfigObservedAt(Instant configObservedAt) {
    this.configObservedAt = configObservedAt;
  }

  public String getConfigSource() {
    return configSource;
  }

  public void setConfigSource(String configSource) {
    this.configSource = configSource;
  }

  public String getPolicyRevision() {
    return policyRevision;
  }

  public void setPolicyRevision(String policyRevision) {
    this.policyRevision = policyRevision;
  }

  public String getPreviewText() {
    return previewText;
  }

  public void setPreviewText(String previewText) {
    this.previewText = previewText;
  }

  public boolean isPreviewTruncated() {
    return previewTruncated;
  }

  public void setPreviewTruncated(boolean previewTruncated) {
    this.previewTruncated = previewTruncated;
  }

  public String getDetailsJson() {
    return detailsJson;
  }

  public void setDetailsJson(String detailsJson) {
    this.detailsJson = detailsJson;
  }

  public String getTestDeliveryStatus() {
    return testDeliveryStatus;
  }

  public void setTestDeliveryStatus(String testDeliveryStatus) {
    this.testDeliveryStatus = testDeliveryStatus;
  }

  public String getTestDeliveryCallId() {
    return testDeliveryCallId;
  }

  public void setTestDeliveryCallId(String testDeliveryCallId) {
    this.testDeliveryCallId = testDeliveryCallId;
  }

  public String getTestDeliveryTargetAlias() {
    return testDeliveryTargetAlias;
  }

  public void setTestDeliveryTargetAlias(String testDeliveryTargetAlias) {
    this.testDeliveryTargetAlias = testDeliveryTargetAlias;
  }

  public Instant getTestDeliveryAt() {
    return testDeliveryAt;
  }

  public void setTestDeliveryAt(Instant testDeliveryAt) {
    this.testDeliveryAt = testDeliveryAt;
  }

  public String getTestDeliveryReason() {
    return testDeliveryReason;
  }

  public void setTestDeliveryReason(String testDeliveryReason) {
    this.testDeliveryReason = testDeliveryReason;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }

  public void setUpdatedAt(Instant updatedAt) {
    this.updatedAt = updatedAt;
  }
}
