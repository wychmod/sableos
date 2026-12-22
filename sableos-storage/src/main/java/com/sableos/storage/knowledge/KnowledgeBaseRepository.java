package com.sableos.storage.knowledge;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** knowledge_bases 仓库。 */
public interface KnowledgeBaseRepository extends JpaRepository<KnowledgeBaseEntity, String> {

  Optional<KnowledgeBaseEntity> findByName(String name);

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "update KnowledgeBaseEntity b set b.activeGenerationId = :generationId, "
          + "b.updatedAt = :updatedAt where b.id = :kbId and b.activeGenerationId = :expectedId")
  int activateIfCurrent(
      @Param("kbId") String kbId,
      @Param("generationId") String generationId,
      @Param("expectedId") String expectedId,
      @Param("updatedAt") java.time.Instant updatedAt);

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "update KnowledgeBaseEntity b set b.activeGenerationId = :generationId, "
          + "b.updatedAt = :updatedAt where b.id = :kbId and b.activeGenerationId is null")
  int activateIfNoCurrent(
      @Param("kbId") String kbId,
      @Param("generationId") String generationId,
      @Param("updatedAt") java.time.Instant updatedAt);
}
