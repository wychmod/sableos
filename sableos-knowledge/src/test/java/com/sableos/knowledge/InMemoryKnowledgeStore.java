package com.sableos.knowledge;

import com.sableos.core.knowledge.ChunkStore;
import com.sableos.core.knowledge.EmbeddingVector;
import com.sableos.core.knowledge.KnowledgeBase;
import com.sableos.core.knowledge.KnowledgeChunk;
import com.sableos.core.knowledge.KnowledgeDocument;
import com.sableos.core.knowledge.KnowledgeDocumentStatus;
import com.sableos.core.knowledge.KnowledgeEmbedding;
import com.sableos.core.knowledge.KnowledgeErrorCode;
import com.sableos.core.knowledge.KnowledgeException;
import com.sableos.core.knowledge.KnowledgeGeneration;
import com.sableos.core.knowledge.KnowledgeGenerationStatus;
import com.sableos.core.knowledge.KnowledgeIds;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/** 单元测试用内存 ChunkStore：保留与 JDBC 适配器一致的关键不变量（单 ACTIVE、维度一致、代隔离）。 */
final class InMemoryKnowledgeStore implements ChunkStore {

  private final ReentrantLock lock = new ReentrantLock();
  private final Map<String, KnowledgeBase> bases = new LinkedHashMap<>();
  private final Map<String, KnowledgeDocument> documents = new LinkedHashMap<>();
  private final Map<String, KnowledgeGeneration> generations = new LinkedHashMap<>();
  private final Map<String, List<KnowledgeChunk>> chunks = new HashMap<>();
  private final Map<String, KnowledgeEmbedding> embeddings = new LinkedHashMap<>();
  private final Map<String, AtomicLong> generationSequence = new HashMap<>();
  private boolean failNextDocumentDelete;

  @Override
  public KnowledgeBase createKnowledgeBase(KnowledgeBase knowledgeBase) {
    lock.lock();
    try {
      if (bases.values().stream().anyMatch(value -> value.name().equals(knowledgeBase.name()))) {
        throw new KnowledgeException(
            KnowledgeErrorCode.KNOWLEDGE_BASE_NAME_CONFLICT, "知识库名称已存在：" + knowledgeBase.name());
      }
      bases.put(knowledgeBase.id(), knowledgeBase);
      return knowledgeBase;
    } finally {
      lock.unlock();
    }
  }

  @Override
  public KnowledgeBase updateKnowledgeBase(KnowledgeBase knowledgeBase) {
    lock.lock();
    try {
      bases.put(knowledgeBase.id(), knowledgeBase);
      return knowledgeBase;
    } finally {
      lock.unlock();
    }
  }

  @Override
  public KnowledgeBase updateKnowledgeBaseMetadata(KnowledgeBase knowledgeBase) {
    lock.lock();
    try {
      KnowledgeBase current = requireBaseLocked(knowledgeBase.id());
      KnowledgeBase updated =
          new KnowledgeBase(
              current.id(),
              knowledgeBase.name(),
              knowledgeBase.description(),
              current.embeddingProvider(),
              current.embeddingModel(),
              current.embeddingDim(),
              knowledgeBase.chunkSize(),
              knowledgeBase.chunkOverlap(),
              current.activeGenerationId(),
              knowledgeBase.status(),
              current.createdAt(),
              knowledgeBase.updatedAt());
      bases.put(current.id(), updated);
      return updated;
    } finally {
      lock.unlock();
    }
  }

  @Override
  public boolean restoreMetadataIfUnchanged(
      String kbId, KnowledgeBase applied, KnowledgeBase previous, Instant updatedAt) {
    lock.lock();
    try {
      KnowledgeBase current = bases.get(kbId);
      if (current == null) {
        return false;
      }
      boolean restoreName =
          !Objects.equals(applied.name(), previous.name())
              && Objects.equals(current.name(), applied.name());
      boolean restoreDescription =
          !Objects.equals(applied.description(), previous.description())
              && Objects.equals(current.description(), applied.description());
      boolean restoreChunkSize =
          applied.chunkSize() != previous.chunkSize() && current.chunkSize() == applied.chunkSize();
      boolean restoreChunkOverlap =
          applied.chunkOverlap() != previous.chunkOverlap()
              && current.chunkOverlap() == applied.chunkOverlap();
      if (!restoreName && !restoreDescription && !restoreChunkSize && !restoreChunkOverlap) {
        return false;
      }
      bases.put(
          kbId,
          new KnowledgeBase(
              current.id(),
              restoreName ? previous.name() : current.name(),
              restoreDescription ? previous.description() : current.description(),
              current.embeddingProvider(),
              current.embeddingModel(),
              current.embeddingDim(),
              restoreChunkSize ? previous.chunkSize() : current.chunkSize(),
              restoreChunkOverlap ? previous.chunkOverlap() : current.chunkOverlap(),
              current.activeGenerationId(),
              current.status(),
              current.createdAt(),
              updatedAt));
      return true;
    } finally {
      lock.unlock();
    }
  }

  @Override
  public boolean compareAndSetEmbedding(
      String kbId,
      EmbeddingConfiguration expected,
      EmbeddingConfiguration updated,
      Instant updatedAt) {
    lock.lock();
    try {
      KnowledgeBase current = bases.get(kbId);
      if (current == null
          || !java.util.Objects.equals(current.embeddingProvider(), expected.provider())
          || !java.util.Objects.equals(current.embeddingModel(), expected.model())
          || !java.util.Objects.equals(current.embeddingDim(), expected.dimension())) {
        return false;
      }
      bases.put(
          kbId,
          new KnowledgeBase(
              current.id(),
              current.name(),
              current.description(),
              updated.provider(),
              updated.model(),
              updated.dimension(),
              current.chunkSize(),
              current.chunkOverlap(),
              current.activeGenerationId(),
              current.status(),
              current.createdAt(),
              updatedAt));
      return true;
    } finally {
      lock.unlock();
    }
  }

  @Override
  public Optional<KnowledgeBase> findKnowledgeBase(String kbId) {
    lock.lock();
    try {
      return Optional.ofNullable(bases.get(kbId));
    } finally {
      lock.unlock();
    }
  }

  @Override
  public Optional<KnowledgeBase> findKnowledgeBaseByName(String name) {
    lock.lock();
    try {
      return bases.values().stream().filter(value -> value.name().equals(name)).findFirst();
    } finally {
      lock.unlock();
    }
  }

  @Override
  public List<KnowledgeBase> listKnowledgeBases() {
    lock.lock();
    try {
      return List.copyOf(bases.values());
    } finally {
      lock.unlock();
    }
  }

  @Override
  public Optional<KnowledgeDocument> findDocumentBySha256(String kbId, String sha256) {
    lock.lock();
    try {
      return documents.values().stream()
          .filter(value -> value.kbId().equals(kbId) && value.sha256().equals(sha256))
          .findFirst();
    } finally {
      lock.unlock();
    }
  }

  @Override
  public Optional<KnowledgeDocument> findDocument(String kbId, String documentId) {
    lock.lock();
    try {
      KnowledgeDocument document = documents.get(documentId);
      return document != null && document.kbId().equals(kbId)
          ? Optional.of(document)
          : Optional.empty();
    } finally {
      lock.unlock();
    }
  }

  @Override
  public List<KnowledgeDocument> listDocuments(String kbId) {
    lock.lock();
    try {
      return documents.values().stream()
          .filter(value -> value.kbId().equals(kbId))
          .sorted(Comparator.comparing(KnowledgeDocument::createdAt).reversed())
          .toList();
    } finally {
      lock.unlock();
    }
  }

  @Override
  public KnowledgeDocument saveDocument(KnowledgeDocument document) {
    lock.lock();
    try {
      boolean duplicate =
          documents.values().stream()
              .anyMatch(
                  value ->
                      value.kbId().equals(document.kbId())
                          && value.sha256().equals(document.sha256())
                          && !value.id().equals(document.id()));
      if (duplicate) {
        throw new KnowledgeException(
            KnowledgeErrorCode.DOCUMENT_DUPLICATE, "同一知识库内已存在相同 SHA-256 文档");
      }
      documents.put(document.id(), document);
      return document;
    } finally {
      lock.unlock();
    }
  }

  @Override
  public KnowledgeDocument updateDocumentStatus(
      String documentId, KnowledgeDocumentStatus status, String errorSummary) {
    lock.lock();
    try {
      KnowledgeDocument document = documents.get(documentId);
      if (document == null) {
        throw new KnowledgeException(KnowledgeErrorCode.DOCUMENT_NOT_FOUND, "文档不存在：" + documentId);
      }
      KnowledgeDocument updated = document.withStatus(status, errorSummary, Instant.now());
      documents.put(documentId, updated);
      return updated;
    } finally {
      lock.unlock();
    }
  }

  @Override
  public void deleteKnowledgeBase(String kbId) {
    lock.lock();
    try {
      requireBaseLocked(kbId);
      List<String> generationIds =
          generations.values().stream()
              .filter(value -> value.kbId().equals(kbId))
              .map(KnowledgeGeneration::id)
              .toList();
      documents.values().removeIf(value -> value.kbId().equals(kbId));
      for (String generationId : generationIds) {
        List<KnowledgeChunk> generationChunks = chunks.remove(generationId);
        if (generationChunks != null) {
          for (KnowledgeChunk chunk : generationChunks) {
            embeddings.remove(chunk.id());
          }
        }
        generations.remove(generationId);
      }
      embeddings.values().removeIf(value -> generationIds.contains(value.generationId()));
      generationSequence.remove(kbId);
      bases.remove(kbId);
    } finally {
      lock.unlock();
    }
  }

  @Override
  public void deleteDocument(String kbId, String documentId) {
    lock.lock();
    try {
      if (failNextDocumentDelete) {
        failNextDocumentDelete = false;
        throw new KnowledgeException(KnowledgeErrorCode.INDEX_BUILD_FAILED, "测试删除回调故障", true);
      }
      KnowledgeDocument document = documents.get(documentId);
      if (document == null || !document.kbId().equals(kbId)) {
        throw new KnowledgeException(KnowledgeErrorCode.DOCUMENT_NOT_FOUND, "文档不存在：" + documentId);
      }
      documents.remove(documentId);
    } finally {
      lock.unlock();
    }
  }

  void failNextDocumentDelete() {
    lock.lock();
    try {
      failNextDocumentDelete = true;
    } finally {
      lock.unlock();
    }
  }

  @Override
  public KnowledgeGeneration createGeneration(String kbId, Integer embeddingDim) {
    lock.lock();
    try {
      long next =
          generationSequence.computeIfAbsent(kbId, ignored -> new AtomicLong()).incrementAndGet();
      KnowledgeGeneration generation =
          new KnowledgeGeneration(
              KnowledgeIds.newGenerationId(),
              kbId,
              next,
              KnowledgeGenerationStatus.BUILDING,
              embeddingDim,
              0,
              0,
              null,
              Instant.now(),
              null);
      generations.put(generation.id(), generation);
      chunks.put(generation.id(), new ArrayList<>());
      return generation;
    } finally {
      lock.unlock();
    }
  }

  @Override
  public Optional<KnowledgeGeneration> findGeneration(String generationId) {
    lock.lock();
    try {
      return Optional.ofNullable(generations.get(generationId));
    } finally {
      lock.unlock();
    }
  }

  @Override
  public List<KnowledgeGeneration> listGenerations(String kbId) {
    lock.lock();
    try {
      return generations.values().stream()
          .filter(value -> value.kbId().equals(kbId))
          .sorted(Comparator.comparingLong(KnowledgeGeneration::generationNo).reversed())
          .toList();
    } finally {
      lock.unlock();
    }
  }

  @Override
  public Optional<KnowledgeGeneration> activeGeneration(String kbId) {
    lock.lock();
    try {
      KnowledgeBase base = bases.get(kbId);
      if (base == null || base.activeGenerationId() == null) {
        return Optional.empty();
      }
      return Optional.ofNullable(generations.get(base.activeGenerationId()));
    } finally {
      lock.unlock();
    }
  }

  @Override
  public void saveChunks(List<KnowledgeChunk> values) {
    lock.lock();
    try {
      for (KnowledgeChunk chunk : values) {
        chunks.computeIfAbsent(chunk.generationId(), ignored -> new ArrayList<>()).add(chunk);
      }
    } finally {
      lock.unlock();
    }
  }

  @Override
  public List<KnowledgeChunk> listChunks(String generationId) {
    lock.lock();
    try {
      return List.copyOf(chunks.getOrDefault(generationId, List.of()));
    } finally {
      lock.unlock();
    }
  }

  @Override
  public void saveEmbedding(KnowledgeEmbedding embedding) {
    lock.lock();
    try {
      Integer existing = embeddingDimensionLocked(embedding.generationId()).orElse(null);
      if (existing != null && existing != embedding.embeddingDim()) {
        throw new KnowledgeException(
            KnowledgeErrorCode.EMBEDDING_DIMENSION_MISMATCH, "同一索引代禁止混存不同维度向量；请新建 STAGING 代全量重建");
      }
      embeddings.put(embedding.chunkId(), embedding);
    } finally {
      lock.unlock();
    }
  }

  @Override
  public void deleteEmbeddingsForGeneration(String generationId) {
    lock.lock();
    try {
      embeddings.values().removeIf(value -> value.generationId().equals(generationId));
    } finally {
      lock.unlock();
    }
  }

  @Override
  public void markGenerationReady(
      String generationId, int docCount, int chunkCount, Integer embeddingDim) {
    lock.lock();
    try {
      KnowledgeGeneration generation = requireGenerationLocked(generationId);
      KnowledgeGenerationStatus status =
          generation.status() == KnowledgeGenerationStatus.ACTIVE
              ? KnowledgeGenerationStatus.ACTIVE
              : KnowledgeGenerationStatus.READY;
      generations.put(
          generationId,
          generation.withStatus(status, embeddingDim, docCount, chunkCount, null, null));
    } finally {
      lock.unlock();
    }
  }

  @Override
  public void markGenerationFailed(String generationId, String errorSummary) {
    lock.lock();
    try {
      KnowledgeGeneration generation = requireGenerationLocked(generationId);
      if (generation.status() == KnowledgeGenerationStatus.ACTIVE) {
        return;
      }
      generations.put(
          generationId,
          generation.withStatus(
              KnowledgeGenerationStatus.FAILED,
              generation.embeddingDim(),
              generation.docCount(),
              generation.chunkCount(),
              errorSummary,
              generation.activatedAt()));
    } finally {
      lock.unlock();
    }
  }

  @Override
  public void activateGeneration(
      String kbId, String generationId, String expectedActiveGenerationId) {
    lock.lock();
    try {
      KnowledgeGeneration target = requireGenerationLocked(generationId);
      if (!target.kbId().equals(kbId)) {
        throw new KnowledgeException(KnowledgeErrorCode.INDEX_BUILD_FAILED, "索引代归属不匹配");
      }
      if (target.status() != KnowledgeGenerationStatus.READY
          && target.status() != KnowledgeGenerationStatus.ACTIVE) {
        throw new KnowledgeException(KnowledgeErrorCode.INDEX_NOT_READY, "索引代未 READY");
      }
      KnowledgeBase base = bases.get(kbId);
      if (base == null) {
        throw new KnowledgeException(KnowledgeErrorCode.KNOWLEDGE_BASE_NOT_FOUND, "知识库不存在");
      }
      if (!java.util.Objects.equals(base.activeGenerationId(), expectedActiveGenerationId)) {
        throw new KnowledgeException(
            KnowledgeErrorCode.INDEX_BUILD_FAILED, "索引代激活冲突：知识库 ACTIVE 指针已由其他写入更新，请基于最新代重试", true);
      }
      for (KnowledgeGeneration generation : generations.values()) {
        if (generation.kbId().equals(kbId)
            && generation.status() == KnowledgeGenerationStatus.ACTIVE
            && !generation.id().equals(generationId)) {
          generations.put(
              generation.id(),
              generation.withStatus(
                  KnowledgeGenerationStatus.RETIRED,
                  generation.embeddingDim(),
                  generation.docCount(),
                  generation.chunkCount(),
                  generation.errorSummary(),
                  generation.activatedAt()));
        }
      }
      generations.put(
          generationId,
          target.withStatus(
              KnowledgeGenerationStatus.ACTIVE,
              target.embeddingDim(),
              target.docCount(),
              target.chunkCount(),
              null,
              Instant.now()));
      bases.put(kbId, base.withActiveGeneration(generationId, Instant.now()));
    } finally {
      lock.unlock();
    }
  }

  @Override
  public List<KeywordMatch> keywordSearch(String kbId, String query, int limit) {
    lock.lock();
    try {
      Optional<KnowledgeGeneration> active = activeGenerationLocked(kbId);
      if (active.isEmpty()) {
        return List.of();
      }
      List<String> terms = terms(query);
      List<KeywordMatch> matches = new ArrayList<>();
      for (KnowledgeChunk chunk : chunks.getOrDefault(active.get().id(), List.of())) {
        String text = (chunk.headingPath() + " " + chunk.content()).toLowerCase(Locale.ROOT);
        double score = 0.0d;
        for (String term : terms) {
          int index = 0;
          while ((index = text.indexOf(term, index)) >= 0) {
            score += 1.0d;
            index += term.length();
          }
        }
        if (score > 0.0d) {
          matches.add(new KeywordMatch(chunk, score));
        }
      }
      matches.sort(
          Comparator.comparingDouble(KeywordMatch::rawScore)
              .reversed()
              .thenComparing(match -> match.chunk().citation(), String.CASE_INSENSITIVE_ORDER));
      return matches.size() <= limit
          ? List.copyOf(matches)
          : List.copyOf(matches.subList(0, limit));
    } finally {
      lock.unlock();
    }
  }

  @Override
  public List<VectorMatch> vectorSearch(String kbId, EmbeddingVector query, int limit) {
    lock.lock();
    try {
      Optional<KnowledgeGeneration> active = activeGenerationLocked(kbId);
      if (active.isEmpty()) {
        return List.of();
      }
      Map<String, KnowledgeChunk> byId = new HashMap<>();
      for (KnowledgeChunk chunk : chunks.getOrDefault(active.get().id(), List.of())) {
        byId.put(chunk.id(), chunk);
      }
      List<VectorMatch> matches = new ArrayList<>();
      for (KnowledgeEmbedding embedding : embeddings.values()) {
        if (!embedding.generationId().equals(active.get().id())) {
          continue;
        }
        KnowledgeChunk chunk = byId.get(embedding.chunkId());
        if (chunk != null) {
          matches.add(new VectorMatch(chunk, query.cosine(embedding.vector())));
        }
      }
      matches.sort(Comparator.comparingDouble(VectorMatch::rawScore).reversed());
      return matches.size() <= limit
          ? List.copyOf(matches)
          : List.copyOf(matches.subList(0, limit));
    } finally {
      lock.unlock();
    }
  }

  @Override
  public Optional<Integer> embeddingDimension(String generationId) {
    lock.lock();
    try {
      return embeddingDimensionLocked(generationId);
    } finally {
      lock.unlock();
    }
  }

  int embeddingsCount(String generationId) {
    lock.lock();
    try {
      return (int)
          embeddings.values().stream()
              .filter(value -> value.generationId().equals(generationId))
              .count();
    } finally {
      lock.unlock();
    }
  }

  private Optional<Integer> embeddingDimensionLocked(String generationId) {
    KnowledgeGeneration generation = generations.get(generationId);
    if (generation != null && generation.embeddingDim() != null) {
      return Optional.of(generation.embeddingDim());
    }
    return embeddings.values().stream()
        .filter(value -> value.generationId().equals(generationId))
        .map(KnowledgeEmbedding::embeddingDim)
        .findFirst();
  }

  private Optional<KnowledgeGeneration> activeGenerationLocked(String kbId) {
    KnowledgeBase base = bases.get(kbId);
    if (base == null || base.activeGenerationId() == null) {
      return Optional.empty();
    }
    return Optional.ofNullable(generations.get(base.activeGenerationId()));
  }

  private KnowledgeGeneration requireGenerationLocked(String generationId) {
    KnowledgeGeneration generation = generations.get(generationId);
    if (generation == null) {
      throw new KnowledgeException(KnowledgeErrorCode.INDEX_NOT_READY, "索引代不存在");
    }
    return generation;
  }

  private KnowledgeBase requireBaseLocked(String kbId) {
    KnowledgeBase base = bases.get(kbId);
    if (base == null) {
      throw new KnowledgeException(KnowledgeErrorCode.KNOWLEDGE_BASE_NOT_FOUND, "知识库不存在：" + kbId);
    }
    return base;
  }

  private static List<String> terms(String query) {
    if (query == null || query.isBlank()) {
      return List.of();
    }
    List<String> result = new ArrayList<>();
    String normalized = query.toLowerCase(Locale.ROOT);
    StringBuilder word = new StringBuilder();
    for (int index = 0; index <= normalized.length(); index++) {
      boolean boundary =
          index == normalized.length()
              || (!Character.isLetterOrDigit(normalized.charAt(index))
                  && normalized.charAt(index) != '_');
      if (boundary) {
        String term = word.toString();
        if (!term.isBlank() && !result.contains(term)) {
          result.add(term);
        }
        word.setLength(0);
      } else {
        word.append(normalized.charAt(index));
      }
    }
    return List.copyOf(result);
  }
}
