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

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "update KnowledgeBaseEntity b set b.name = :name, b.description = :description, "
          + "b.chunkSize = :chunkSize, b.chunkOverlap = :chunkOverlap, b.status = :status, "
          + "b.updatedAt = :updatedAt where b.id = :kbId")
  int updateMetadata(
      @Param("kbId") String kbId,
      @Param("name") String name,
      @Param("description") String description,
      @Param("chunkSize") int chunkSize,
      @Param("chunkOverlap") int chunkOverlap,
      @Param("status") String status,
      @Param("updatedAt") java.time.Instant updatedAt);

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "update KnowledgeBaseEntity b set "
          + "b.name = case when b.name = :appliedName then :previousName else b.name end, "
          + "b.description = case when "
          + "((:appliedDescription is null and b.description is null) "
          + "or b.description = :appliedDescription) then :previousDescription else b.description end, "
          + "b.chunkSize = case when b.chunkSize = :appliedChunkSize then :previousChunkSize else b.chunkSize end, "
          + "b.chunkOverlap = case when b.chunkOverlap = :appliedChunkOverlap then :previousChunkOverlap else b.chunkOverlap end, "
          + "b.updatedAt = :updatedAt where b.id = :kbId and ("
          + "b.name = :appliedName "
          + "or ((:appliedDescription is null and b.description is null) "
          + "or b.description = :appliedDescription) "
          + "or b.chunkSize = :appliedChunkSize "
          + "or b.chunkOverlap = :appliedChunkOverlap)")
  int restoreMetadataIfMatches(
      @Param("kbId") String kbId,
      @Param("appliedName") String appliedName,
      @Param("appliedDescription") String appliedDescription,
      @Param("appliedChunkSize") int appliedChunkSize,
      @Param("appliedChunkOverlap") int appliedChunkOverlap,
      @Param("previousName") String previousName,
      @Param("previousDescription") String previousDescription,
      @Param("previousChunkSize") int previousChunkSize,
      @Param("previousChunkOverlap") int previousChunkOverlap,
      @Param("updatedAt") java.time.Instant updatedAt);

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "update KnowledgeBaseEntity b set b.embeddingProvider = :embeddingProvider, "
          + "b.embeddingModel = :embeddingModel, b.embeddingDim = :embeddingDim, "
          + "b.updatedAt = :updatedAt where b.id = :kbId and "
          + "((:expectedProvider is null and b.embeddingProvider is null) "
          + "or b.embeddingProvider = :expectedProvider) and "
          + "((:expectedModel is null and b.embeddingModel is null) "
          + "or b.embeddingModel = :expectedModel) and "
          + "((:expectedDim is null and b.embeddingDim is null) "
          + "or b.embeddingDim = :expectedDim)")
  int updateEmbeddingIfMatches(
      @Param("kbId") String kbId,
      @Param("expectedProvider") String expectedProvider,
      @Param("expectedModel") String expectedModel,
      @Param("expectedDim") Integer expectedDim,
      @Param("embeddingProvider") String embeddingProvider,
      @Param("embeddingModel") String embeddingModel,
      @Param("embeddingDim") Integer embeddingDim,
      @Param("updatedAt") java.time.Instant updatedAt);
}
