package com.sableos.storage.artifact;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** {@code artifact_protected_references} 仓库（034）。 */
public interface ArtifactProtectedReferenceRepository
    extends JpaRepository<ArtifactProtectedReferenceEntity, ArtifactProtectedReferenceEntity.Key> {

  long countByIdWorkspaceKeyAndIdArtifactId(String workspaceKey, String artifactId);

  /** 批量计数：预览一页只查一次。 */
  @Query(
      "select r.id.artifactId, count(r) from ArtifactProtectedReferenceEntity r "
          + "where r.id.workspaceKey = :workspaceKey and r.id.artifactId in :artifactIds "
          + "group by r.id.artifactId")
  List<Object[]> countByArtifactIds(
      @Param("workspaceKey") String workspaceKey, @Param("artifactIds") List<String> artifactIds);

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional(rollbackFor = Exception.class)
  @Query(
      "delete from ArtifactProtectedReferenceEntity r "
          + "where r.id.workspaceKey = :workspaceKey and r.id.artifactId = :artifactId "
          + "and r.id.referenceId = :referenceId")
  int deleteReference(
      @Param("workspaceKey") String workspaceKey,
      @Param("artifactId") String artifactId,
      @Param("referenceId") String referenceId);
}
