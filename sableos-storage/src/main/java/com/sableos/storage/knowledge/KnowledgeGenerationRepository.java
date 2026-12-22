package com.sableos.storage.knowledge;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** knowledge_index_generations 仓库。 */
public interface KnowledgeGenerationRepository
    extends JpaRepository<KnowledgeGenerationEntity, String> {

  List<KnowledgeGenerationEntity> findByKbIdOrderByGenerationNoDesc(String kbId);

  Optional<KnowledgeGenerationEntity> findFirstByKbIdOrderByGenerationNoDesc(String kbId);

  Optional<KnowledgeGenerationEntity> findFirstByKbIdAndStatusOrderByGenerationNoDesc(
      String kbId, String status);

  void deleteByKbId(String kbId);

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "update KnowledgeGenerationEntity g set g.status = 'RETIRED' "
          + "where g.kbId = :kbId and g.status = 'ACTIVE' and g.id <> :keepId")
  int retireOtherActive(@Param("kbId") String kbId, @Param("keepId") String keepId);

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "update KnowledgeGenerationEntity g set g.status = 'FAILED', "
          + "g.errorSummary = :errorSummary where g.id = :generationId and g.status <> 'ACTIVE'")
  int markFailedIfNotActive(
      @Param("generationId") String generationId, @Param("errorSummary") String errorSummary);
}
