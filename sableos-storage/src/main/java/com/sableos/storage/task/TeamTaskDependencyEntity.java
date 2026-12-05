package com.sableos.storage.task;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.time.Instant;

/** team_task_dependencies 表实体（024）：有向依赖边。 */
@Entity
@Table(name = "team_task_dependencies")
@IdClass(TeamTaskDependencyId.class)
public class TeamTaskDependencyEntity {

  @Id
  @Column(name = "task_id", length = 64, nullable = false)
  private String taskId;

  @Id
  @Column(name = "depends_on_task_id", length = 64, nullable = false)
  private String dependsOnTaskId;

  @Column(name = "scope_id", length = 128, nullable = false)
  private String scopeId;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  public String getTaskId() {
    return taskId;
  }

  public void setTaskId(String taskId) {
    this.taskId = taskId;
  }

  public String getDependsOnTaskId() {
    return dependsOnTaskId;
  }

  public void setDependsOnTaskId(String dependsOnTaskId) {
    this.dependsOnTaskId = dependsOnTaskId;
  }

  public String getScopeId() {
    return scopeId;
  }

  public void setScopeId(String scopeId) {
    this.scopeId = scopeId;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public void setCreatedAt(Instant createdAt) {
    this.createdAt = createdAt;
  }
}
