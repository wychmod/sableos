package com.sableos.storage.filechange;

import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** task_workspaces 仓储（025）。 */
public interface TaskWorkspaceRepository extends JpaRepository<TaskWorkspaceEntity, String> {

  Optional<TaskWorkspaceEntity> findByRootPathAndStatus(String rootPath, String status);

  Optional<TaskWorkspaceEntity> findFirstByRunIdAndStatus(String runId, String status);

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "update TaskWorkspaceEntity w set w.status = :status, w.cleanupReason = :cleanupReason,"
          + " w.cleanedBy = :cleanedBy, w.cleanedAt = :cleanedAt, w.updatedAt = :cleanedAt"
          + " where w.workspaceId = :workspaceId")
  int updateStatus(
      @Param("workspaceId") String workspaceId,
      @Param("status") String status,
      @Param("cleanupReason") String cleanupReason,
      @Param("cleanedBy") String cleanedBy,
      @Param("cleanedAt") Instant cleanedAt);
}
