package com.sableos.storage.skill;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * {@code skill_packages} 表的 JPA 映射（028，Flyway V16）。
 *
 * <p>表结构的唯一权威是 Flyway 双轨迁移脚本，本类只做映射，禁用 ddl-auto 改结构。 同一 {@code name} 至多一个 {@code ACTIVE} 由库级部分唯一索引
 * {@code uq_skill_packages_single_active} 兜底，状态迁移一律走条件 {@code UPDATE}。
 */
@Entity
@Table(name = "skill_packages")
public class SkillPackageEntity {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "name", nullable = false, length = 64)
  private String name;

  @Column(name = "version", nullable = false, length = 64)
  private String version;

  @Column(name = "source_type", nullable = false, length = 32)
  private String sourceType;

  @Column(name = "source_ref", nullable = false)
  private String sourceRef;

  @Column(name = "sha256", nullable = false, length = 64)
  private String sha256;

  @Column(name = "description")
  private String description;

  @Column(name = "total_bytes", nullable = false)
  private long totalBytes;

  @Column(name = "file_count", nullable = false)
  private int fileCount;

  @Column(name = "status", nullable = false, length = 24)
  private String status;

  @Column(name = "validation_summary")
  private String validationSummary;

  @Column(name = "imported_by", nullable = false, length = 128)
  private String importedBy;

  @Column(name = "imported_at", nullable = false)
  private Instant importedAt;

  @Column(name = "activated_at")
  private Instant activatedAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  /** JPA 要求的无参构造。 */
  protected SkillPackageEntity() {}

  public SkillPackageEntity(
      Long id,
      String name,
      String version,
      String sourceType,
      String sourceRef,
      String sha256,
      String description,
      long totalBytes,
      int fileCount,
      String status,
      String validationSummary,
      String importedBy,
      Instant importedAt,
      Instant activatedAt,
      Instant updatedAt) {
    this.id = id;
    this.name = name;
    this.version = version;
    this.sourceType = sourceType;
    this.sourceRef = sourceRef;
    this.sha256 = sha256;
    this.description = description;
    this.totalBytes = totalBytes;
    this.fileCount = fileCount;
    this.status = status;
    this.validationSummary = validationSummary;
    this.importedBy = importedBy;
    this.importedAt = importedAt;
    this.activatedAt = activatedAt;
    this.updatedAt = updatedAt;
  }

  public Long getId() {
    return id;
  }

  public void setId(Long id) {
    this.id = id;
  }

  public String getName() {
    return name;
  }

  public void setName(String name) {
    this.name = name;
  }

  public String getVersion() {
    return version;
  }

  public void setVersion(String version) {
    this.version = version;
  }

  public String getSourceType() {
    return sourceType;
  }

  public void setSourceType(String sourceType) {
    this.sourceType = sourceType;
  }

  public String getSourceRef() {
    return sourceRef;
  }

  public void setSourceRef(String sourceRef) {
    this.sourceRef = sourceRef;
  }

  public String getSha256() {
    return sha256;
  }

  public void setSha256(String sha256) {
    this.sha256 = sha256;
  }

  public String getDescription() {
    return description;
  }

  public void setDescription(String description) {
    this.description = description;
  }

  public long getTotalBytes() {
    return totalBytes;
  }

  public void setTotalBytes(long totalBytes) {
    this.totalBytes = totalBytes;
  }

  public int getFileCount() {
    return fileCount;
  }

  public void setFileCount(int fileCount) {
    this.fileCount = fileCount;
  }

  public String getStatus() {
    return status;
  }

  public void setStatus(String status) {
    this.status = status;
  }

  public String getValidationSummary() {
    return validationSummary;
  }

  public void setValidationSummary(String validationSummary) {
    this.validationSummary = validationSummary;
  }

  public String getImportedBy() {
    return importedBy;
  }

  public void setImportedBy(String importedBy) {
    this.importedBy = importedBy;
  }

  public Instant getImportedAt() {
    return importedAt;
  }

  public void setImportedAt(Instant importedAt) {
    this.importedAt = importedAt;
  }

  public Instant getActivatedAt() {
    return activatedAt;
  }

  public void setActivatedAt(Instant activatedAt) {
    this.activatedAt = activatedAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }

  public void setUpdatedAt(Instant updatedAt) {
    this.updatedAt = updatedAt;
  }
}
