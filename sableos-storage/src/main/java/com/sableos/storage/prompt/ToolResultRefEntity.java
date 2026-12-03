package com.sableos.storage.prompt;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.time.Instant;
import org.springframework.data.domain.Persistable;

/**
 * tool_result_refs 表的 JPA 映射（列语义见 specs/019-context-budget/data-model.md §3.1）。
 *
 * <p>表结构唯一权威是 Flyway 双轨 V9；本类只做映射，禁用 {@code ddl-auto} 改结构。主键 {@code ref_id} 是赋值型字符串，故实现 {@link
 * Persistable} 并用 {@code insertPending} 区分「新行插入」与「按主键合并」，与 {@code SessionEntity} 同口径。
 */
@Entity
@Table(name = "tool_result_refs")
public class ToolResultRefEntity implements Persistable<String> {

  private static final long serialVersionUID = 1L;

  /** 仅当调用方明确要求本次按新行插入时为 true；插入或加载后自动清除。 */
  @Transient private boolean insertPending;

  @Id
  @Column(name = "ref_id", nullable = false)
  private String refId;

  @Column(name = "session_id", nullable = false)
  private String sessionId;

  @Column(name = "run_id")
  private String runId;

  @Column(name = "tool_invocation_id")
  private Long toolInvocationId;

  @Column(name = "tool_call_id")
  private String toolCallId;

  @Column(name = "message_index", nullable = false)
  private int messageIndex;

  @Column(name = "tool_name", nullable = false)
  private String toolName;

  @Column(name = "original_chars", nullable = false)
  private int originalChars;

  @Column(name = "original_tokens_est", nullable = false)
  private int originalTokensEst;

  @Column(name = "snippet_text", nullable = false)
  private String snippetText;

  @Column(name = "content_sha256", nullable = false)
  private String contentSha256;

  @Column(name = "storage_kind", nullable = false)
  private String storageKind;

  @Column(name = "cached_content")
  private String cachedContent;

  @Column(name = "artifact_id")
  private String artifactId;

  @Column(name = "status", nullable = false)
  private String status;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "expires_at")
  private Instant expiresAt;

  /** JPA 要求的无参构造。 */
  protected ToolResultRefEntity() {}

  /** 下一次 {@code save} 按新行插入。 */
  public void insertAsNew() {
    this.insertPending = true;
  }

  @Override
  public String getId() {
    return refId;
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

  @PrePersist
  void fillDefaults() {
    if (createdAt == null) {
      createdAt = Instant.now();
    }
    if (status == null) {
      status = "AVAILABLE";
    }
    if (storageKind == null) {
      storageKind = "INLINE_CACHE";
    }
    if (snippetText == null) {
      snippetText = "";
    }
  }

  public String getRefId() {
    return refId;
  }

  public void setRefId(String refId) {
    this.refId = refId;
  }

  public String getSessionId() {
    return sessionId;
  }

  public void setSessionId(String sessionId) {
    this.sessionId = sessionId;
  }

  public String getRunId() {
    return runId;
  }

  public void setRunId(String runId) {
    this.runId = runId;
  }

  public Long getToolInvocationId() {
    return toolInvocationId;
  }

  public void setToolInvocationId(Long toolInvocationId) {
    this.toolInvocationId = toolInvocationId;
  }

  public String getToolCallId() {
    return toolCallId;
  }

  public void setToolCallId(String toolCallId) {
    this.toolCallId = toolCallId;
  }

  public int getMessageIndex() {
    return messageIndex;
  }

  public void setMessageIndex(int messageIndex) {
    this.messageIndex = messageIndex;
  }

  public String getToolName() {
    return toolName;
  }

  public void setToolName(String toolName) {
    this.toolName = toolName;
  }

  public int getOriginalChars() {
    return originalChars;
  }

  public void setOriginalChars(int originalChars) {
    this.originalChars = originalChars;
  }

  public int getOriginalTokensEst() {
    return originalTokensEst;
  }

  public void setOriginalTokensEst(int originalTokensEst) {
    this.originalTokensEst = originalTokensEst;
  }

  public String getSnippetText() {
    return snippetText;
  }

  public void setSnippetText(String snippetText) {
    this.snippetText = snippetText;
  }

  public String getContentSha256() {
    return contentSha256;
  }

  public void setContentSha256(String contentSha256) {
    this.contentSha256 = contentSha256;
  }

  public String getStorageKind() {
    return storageKind;
  }

  public void setStorageKind(String storageKind) {
    this.storageKind = storageKind;
  }

  public String getCachedContent() {
    return cachedContent;
  }

  public void setCachedContent(String cachedContent) {
    this.cachedContent = cachedContent;
  }

  public String getArtifactId() {
    return artifactId;
  }

  public void setArtifactId(String artifactId) {
    this.artifactId = artifactId;
  }

  public String getStatus() {
    return status;
  }

  public void setStatus(String status) {
    this.status = status;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public void setCreatedAt(Instant createdAt) {
    this.createdAt = createdAt;
  }

  public Instant getExpiresAt() {
    return expiresAt;
  }

  public void setExpiresAt(Instant expiresAt) {
    this.expiresAt = expiresAt;
  }
}
