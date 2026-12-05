package com.sableos.storage.task;

import java.io.Serializable;
import java.util.Objects;

/** team_task_dependencies 复合主键（024）：{@code (task_id, depends_on_task_id)}。 */
public class TeamTaskDependencyId implements Serializable {

  private static final long serialVersionUID = 1L;

  private String taskId;
  private String dependsOnTaskId;

  public TeamTaskDependencyId() {}

  public TeamTaskDependencyId(String taskId, String dependsOnTaskId) {
    this.taskId = taskId;
    this.dependsOnTaskId = dependsOnTaskId;
  }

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

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof TeamTaskDependencyId that)) {
      return false;
    }
    return Objects.equals(taskId, that.taskId)
        && Objects.equals(dependsOnTaskId, that.dependsOnTaskId);
  }

  @Override
  public int hashCode() {
    return Objects.hash(taskId, dependsOnTaskId);
  }
}
