package com.sableos.storage.artifact;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/** {@code artifact_cleanup_items} 仓库（034）。 */
public interface ArtifactCleanupItemRepository
    extends JpaRepository<ArtifactCleanupItemEntity, ArtifactCleanupItemEntity.Key> {

  List<ArtifactCleanupItemEntity> findByIdWorkspaceKeyAndIdCleanupRunIdOrderByIdArtifactIdAsc(
      String workspaceKey, String cleanupRunId);

  Optional<ArtifactCleanupItemEntity> findByIdWorkspaceKeyAndIdCleanupRunIdAndIdArtifactId(
      String workspaceKey, String cleanupRunId, String artifactId);

  /** 撤销未执行批次时清逐项流水。 */
  void deleteByIdWorkspaceKeyAndIdCleanupRunId(String workspaceKey, String cleanupRunId);
}
