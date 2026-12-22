package com.sableos.storage.knowledge;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** knowledge_embeddings 仓库。 */
public interface KnowledgeEmbeddingRepository
    extends JpaRepository<KnowledgeEmbeddingEntity, String> {

  List<KnowledgeEmbeddingEntity> findByGenerationId(String generationId);

  Optional<KnowledgeEmbeddingEntity> findFirstByGenerationId(String generationId);

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query("delete from KnowledgeEmbeddingEntity e where e.generationId = :generationId")
  int deleteByGenerationId(@Param("generationId") String generationId);

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query("delete from KnowledgeEmbeddingEntity e where e.kbId = :kbId")
  int deleteByKbId(@Param("kbId") String kbId);
}
