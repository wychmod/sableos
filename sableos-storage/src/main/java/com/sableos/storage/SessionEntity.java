package com.sableos.storage;

import com.sableos.core.session.SessionCursorCodec;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.time.Instant;
import org.springframework.data.domain.Persistable;

/**
 * sessions 表的 JPA 映射（列语义见 specs/003-lesson18-cli/data-model.md §2、contracts/sessions-schema.md）。
 *
 * <p>命名取 {@code SessionEntity} 而非 {@code Session}，避免与 core 领域类 {@code
 * com.sableos.core.session.Session} 撞名（research D-03）； 二者由 {@code JpaSessionManager} 映射。表结构唯一权威是
 * Flyway 双轨迁移脚本，本类只做映射，禁用 ddl-auto 改结构。
 *
 * <p>{@code session_id} 是主键且**非自增**——由 {@code SessionManager.sessionId(channel,user,profile)}
 * 生成后写入。
 */
@Entity
@Table(name = "sessions")
public class SessionEntity implements Persistable<String> {

  private static final long serialVersionUID = 1L;

  /**
   * 仅当调用方明确要求「这次按新行插入」时为 true。
   *
   * <p>赋值型 {@code @Id} 没有 {@code @GeneratedValue}，Spring Data 的 {@code isNew()} 会退化成 {@code id ==
   * null}。主键已赋值时 {@code save}/{@code saveAndFlush} 走 {@code merge}：行已存在就更新，主键冲突根本不抛，还会把已有 {@code
   * messages_json} 覆盖掉。本标志让插入路径走 {@code persist}，冲突才变成可捕获的约束异常。默认 false，加载后的更新与 {@code
   * archive}/{@code save} 仍走 merge，行为不变。
   */
  @Transient private boolean insertPending;

  @Id
  @Column(name = "session_id", nullable = false)
  private String sessionId;

  @Column(name = "profile_name", nullable = false)
  private String profileName;

  @Column(name = "channel", nullable = false)
  private String channel;

  @Column(name = "user_id", nullable = false)
  private String userId;

  @Column(name = "messages_json", nullable = false)
  private String messagesJson;

  @Column(name = "status", nullable = false)
  private String status;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "last_active_at", nullable = false)
  private Instant lastActiveAt;

  @Column(name = "archived_at")
  private Instant archivedAt;

  @Column(name = "owner_principal_id")
  private String ownerPrincipalId;

  @Column(name = "visibility", nullable = false)
  private String visibility;

  @Column(name = "history_version", nullable = false)
  private long historyVersion;

  /** JPA 要求的无参构造。 */
  protected SessionEntity() {}

  /** 下一次 {@code save}/{@code saveAndFlush} 按新行插入。插入成功或从库加载后自动清除。 */
  public void insertAsNew() {
    this.insertPending = true;
  }

  @Override
  public String getId() {
    return sessionId;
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
    Instant now = Instant.now();
    if (createdAt == null) {
      createdAt = now;
    }
    if (lastActiveAt == null) {
      lastActiveAt = now;
    }
    if (status == null) {
      status = "active";
    }
    if (messagesJson == null) {
      messagesJson = "[]";
    }
    if (visibility == null || visibility.isBlank()) {
      visibility = "unprotected";
    }
    normalizeLastActiveAt();
  }

  /** 与游标毫秒精度保持一致，避免 PostgreSQL 的微秒残留破坏同一毫秒内的 Keyset 分页。 */
  @PreUpdate
  void normalizeLastActiveAt() {
    lastActiveAt = SessionCursorCodec.normalizeToMillis(lastActiveAt);
  }

  public String getSessionId() {
    return sessionId;
  }

  public void setSessionId(String sessionId) {
    this.sessionId = sessionId;
  }

  public String getProfileName() {
    return profileName;
  }

  public void setProfileName(String profileName) {
    this.profileName = profileName;
  }

  public String getChannel() {
    return channel;
  }

  public void setChannel(String channel) {
    this.channel = channel;
  }

  public String getUserId() {
    return userId;
  }

  public void setUserId(String userId) {
    this.userId = userId;
  }

  public String getMessagesJson() {
    return messagesJson;
  }

  public void setMessagesJson(String messagesJson) {
    this.messagesJson = messagesJson;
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

  public Instant getLastActiveAt() {
    return lastActiveAt;
  }

  public void setLastActiveAt(Instant lastActiveAt) {
    this.lastActiveAt = lastActiveAt;
  }

  public Instant getArchivedAt() {
    return archivedAt;
  }

  public void setArchivedAt(Instant archivedAt) {
    this.archivedAt = archivedAt;
  }

  public String getOwnerPrincipalId() {
    return ownerPrincipalId;
  }

  public void setOwnerPrincipalId(String ownerPrincipalId) {
    this.ownerPrincipalId = ownerPrincipalId;
  }

  public String getVisibility() {
    return visibility;
  }

  public void setVisibility(String visibility) {
    this.visibility = visibility;
  }

  public long getHistoryVersion() {
    return historyVersion;
  }

  public void setHistoryVersion(long historyVersion) {
    this.historyVersion = historyVersion;
  }
}
