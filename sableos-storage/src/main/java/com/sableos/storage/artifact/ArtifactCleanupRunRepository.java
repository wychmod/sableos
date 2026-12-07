package com.sableos.storage.artifact;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/** {@code artifact_cleanup_runs} 仓库（034）。 */
public interface ArtifactCleanupRunRepository
    extends JpaRepository<ArtifactCleanupRunEntity, String> {

  Optional<ArtifactCleanupRunEntity> findByWorkspaceKeyAndCleanupRunId(
      String workspaceKey, String cleanupRunId);

  Optional<ArtifactCleanupRunEntity> findByWorkspaceKeyAndExecutedByAndIdempotencyKey(
      String workspaceKey, String executedBy, String idempotencyKey);

  List<ArtifactCleanupRunEntity> findByWorkspaceKeyAndStatusInOrderByRequestedAtAsc(
      String workspaceKey, Collection<String> statuses);
}
