package com.sableos.storage.memory;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * memory_entries 表的 JPA 映射（列语义见 specs/006-memory-service-backends/data-model.md 与 027 的 V15 扩列）。
 *
 * <p>表结构的唯一权威是 Flyway 双轨迁移脚本，本类只做映射，禁用 ddl-auto 改结构。
 *
 * <p>027 起追加 7 个可空列承载来源 / 分类 / 有效期 / 作废审计 / 幂等关联键；既有行全部为 {@code NULL}，按「无过期、未作废、无关联」解析。
 */
@Entity
@Table(name = "memory_entries")
public class MemoryEntryEntity {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "profile_name", nullable = false)
  private String profileName;

  @Column(name = "scope", nullable = false, length = 16)
  private String scope;

  @Column(name = "content", nullable = false)
  private String content;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "source_run_id", length = 64)
  private String sourceRunId;

  @Column(name = "source_session_id")
  private String sourceSessionId;

  @Column(name = "category", length = 32)
  private String category;

  @Column(name = "expires_at")
  private Instant expiresAt;

  @Column(name = "invalidated_at")
  private Instant invalidatedAt;

  @Column(name = "invalidated_by")
  private String invalidatedBy;

  @Column(name = "correlation_id", length = 64)
  private String correlationId;

  /** JPA 要求的无参构造。 */
  protected MemoryEntryEntity() {}

  public MemoryEntryEntity(String profileName, String scope, String content, Instant createdAt) {
    this.profileName = profileName;
    this.scope = scope;
    this.content = content;
    this.createdAt = createdAt;
  }

  @PrePersist
  void fillCreatedAt() {
    if (createdAt == null) {
      createdAt = Instant.now();
    }
  }

  public Long getId() {
    return id;
  }

  public String getProfileName() {
    return profileName;
  }

  public void setProfileName(String profileName) {
    this.profileName = profileName;
  }

  public String getScope() {
    return scope;
  }

  public void setScope(String scope) {
    this.scope = scope;
  }

  public String getContent() {
    return content;
  }

  public void setContent(String content) {
    this.content = content;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public void setCreatedAt(Instant createdAt) {
    this.createdAt = createdAt;
  }

  public String getSourceRunId() {
    return sourceRunId;
  }

  public void setSourceRunId(String sourceRunId) {
    this.sourceRunId = sourceRunId;
  }

  public String getSourceSessionId() {
    return sourceSessionId;
  }

  public void setSourceSessionId(String sourceSessionId) {
    this.sourceSessionId = sourceSessionId;
  }

  public String getCategory() {
    return category;
  }

  public void setCategory(String category) {
    this.category = category;
  }

  public Instant getExpiresAt() {
    return expiresAt;
  }

  public void setExpiresAt(Instant expiresAt) {
    this.expiresAt = expiresAt;
  }

  public Instant getInvalidatedAt() {
    return invalidatedAt;
  }

  public void setInvalidatedAt(Instant invalidatedAt) {
    this.invalidatedAt = invalidatedAt;
  }

  public String getInvalidatedBy() {
    return invalidatedBy;
  }

  public void setInvalidatedBy(String invalidatedBy) {
    this.invalidatedBy = invalidatedBy;
  }

  public String getCorrelationId() {
    return correlationId;
  }

  public void setCorrelationId(String correlationId) {
    this.correlationId = correlationId;
  }
}
