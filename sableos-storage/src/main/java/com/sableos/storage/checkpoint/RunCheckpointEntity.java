package com.sableos.storage.checkpoint;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import org.springframework.data.domain.Persistable;

/**
 * {@code run_checkpoints} 表映射（057 / Flyway V22）。主键由运行时生成，不是自增。
 *
 * <p><b>实现 {@link Persistable} 是必要的</b>：主键是运行时赋值的字符串，Spring Data 的 {@code save()} 对「已有 id」的实体 会走
 * {@code merge}（先查再改），于是 {@code (run_id, version)} 撞车时不是被唯一索引拒绝，而是静默把已有行改掉——「追加」就变成了 「覆盖」。{@link
 * #isNew()} 恒为 {@code true} 让仓储一律走 {@code persist}，唯一索引这才真正生效。
 */
@Entity
@Table(name = "run_checkpoints")
public class RunCheckpointEntity implements Persistable<String> {

  @Id
  @Column(name = "checkpoint_id", nullable = false, length = 64)
  private String checkpointId;

  @Column(name = "run_id", nullable = false, length = 64)
  private String runId;

  @Column(name = "session_id", nullable = false)
  private String sessionId;

  @Column(name = "version", nullable = false)
  private long version;

  @Column(name = "kind", nullable = false, length = 32)
  private String kind;

  @Column(name = "status", nullable = false, length = 16)
  private String status;

  @Column(name = "terminal_phase", length = 16)
  private String terminalPhase;

  @Column(name = "payload_json", nullable = false)
  private String payloadJson;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  public String getCheckpointId() {
    return checkpointId;
  }

  /**
   * 快照行只增不改：恒为 {@code true} 让仓储走 {@code persist}（插入），而不是对已存在的 id 做 {@code merge}。
   *
   * @return 恒 {@code true}
   */
  @Override
  public boolean isNew() {
    return true;
  }

  /** {@link Persistable} 要求的标识访问器，与 {@link #getCheckpointId()} 同源。 */
  @Override
  public String getId() {
    return checkpointId;
  }

  public void setCheckpointId(String checkpointId) {
    this.checkpointId = checkpointId;
  }

  public String getRunId() {
    return runId;
  }

  public void setRunId(String runId) {
    this.runId = runId;
  }

  public String getSessionId() {
    return sessionId;
  }

  public void setSessionId(String sessionId) {
    this.sessionId = sessionId;
  }

  public long getVersion() {
    return version;
  }

  public void setVersion(long version) {
    this.version = version;
  }

  public String getKind() {
    return kind;
  }

  public void setKind(String kind) {
    this.kind = kind;
  }

  public String getStatus() {
    return status;
  }

  public void setStatus(String status) {
    this.status = status;
  }

  public String getTerminalPhase() {
    return terminalPhase;
  }

  public void setTerminalPhase(String terminalPhase) {
    this.terminalPhase = terminalPhase;
  }

  public String getPayloadJson() {
    return payloadJson;
  }

  public void setPayloadJson(String payloadJson) {
    this.payloadJson = payloadJson;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public void setCreatedAt(Instant createdAt) {
    this.createdAt = createdAt;
  }
}
