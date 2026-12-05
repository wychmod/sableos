package com.sableos.storage.task;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

/** team_task_dependencies 仓储（024）。 */
public interface TeamTaskDependencyRepository
    extends JpaRepository<TeamTaskDependencyEntity, TeamTaskDependencyId> {

  List<TeamTaskDependencyEntity> findByScopeIdOrderByTaskIdAscDependsOnTaskIdAsc(String scopeId);

  List<TeamTaskDependencyEntity> findByTaskIdOrderByDependsOnTaskIdAsc(String taskId);

  void deleteByTaskId(String taskId);
}
