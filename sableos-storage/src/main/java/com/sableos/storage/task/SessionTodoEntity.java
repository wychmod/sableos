package com.sableos.storage.task;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Instant;
import org.springframework.data.domain.Persistable;

/** session_todos 表实体（024）：每个会话最多一行，整表覆盖写。 */
@Entity
@Table(name = "session_todos")
public class SessionTodoEntity implements Persistable<String> {

  @Id
  @Column(name = "session_id", length = 255, nullable = false)
  private String sessionId;

  @Column(name = "items_json", nullable = false)
  private String itemsJson;

  @Column(name = "item_count", nullable = false)
  private int itemCount;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  private transient boolean insertPending = true;

  @PrePersist
  void markInsertPending() {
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

  /** 强制按 INSERT 处理（覆盖既有行时先删后插的场景）。 */
  public void insertAsNew() {
    this.insertPending = true;
  }

  public String getSessionId() {
    return sessionId;
  }

  public void setSessionId(String sessionId) {
    this.sessionId = sessionId;
  }

  public String getItemsJson() {
    return itemsJson;
  }

  public void setItemsJson(String itemsJson) {
    this.itemsJson = itemsJson;
  }

  public int getItemCount() {
    return itemCount;
  }

  public void setItemCount(int itemCount) {
    this.itemCount = itemCount;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }

  public void setUpdatedAt(Instant updatedAt) {
    this.updatedAt = updatedAt;
  }
}
