package com.sableos.storage.task;

import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** team_tasks 仓储（024）：单项更新一律走 {@code WHERE task_id = ? AND version = ?} 条件 CAS，返回受影响行数。 */
public interface TeamTaskRepository extends JpaRepository<TeamTaskEntity, String> {

  List<TeamTaskEntity> findByScopeIdOrderByCreatedAtAscTaskIdAsc(String scopeId);

  /**
   * 条件版本 CAS：命中行数必须等于 1，否则调用方转抛版本冲突。
   *
   * @return 受影响行数
   */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "UPDATE TeamTaskEntity t SET t.title = :title, t.description = :description,"
          + " t.status = :status, t.assigneePrincipalId = :assigneePrincipalId,"
          + " t.blockedReason = :blockedReason, t.childRunId = :childRunId,"
          + " t.version = t.version + 1, t.updatedAt = :updatedAt, t.completedAt = :completedAt"
          + " WHERE t.taskId = :taskId AND t.version = :expectedVersion")
  int compareAndUpdate(
      @Param("taskId") String taskId,
      @Param("expectedVersion") long expectedVersion,
      @Param("title") String title,
      @Param("description") String description,
      @Param("status") String status,
      @Param("assigneePrincipalId") String assigneePrincipalId,
      @Param("blockedReason") String blockedReason,
      @Param("childRunId") String childRunId,
      @Param("updatedAt") Instant updatedAt,
      @Param("completedAt") Instant completedAt);
}
