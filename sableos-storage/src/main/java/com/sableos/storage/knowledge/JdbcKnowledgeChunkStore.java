package com.sableos.storage.knowledge;

import com.sableos.core.knowledge.ChunkStore;
import com.sableos.core.knowledge.ChunkStore.EmbeddingConfiguration;
import com.sableos.core.knowledge.EmbeddingVector;
import com.sableos.core.knowledge.KnowledgeBase;
import com.sableos.core.knowledge.KnowledgeBaseStatus;
import com.sableos.core.knowledge.KnowledgeChunk;
import com.sableos.core.knowledge.KnowledgeDocument;
import com.sableos.core.knowledge.KnowledgeDocumentStatus;
import com.sableos.core.knowledge.KnowledgeEmbedding;
import com.sableos.core.knowledge.KnowledgeErrorCode;
import com.sableos.core.knowledge.KnowledgeException;
import com.sableos.core.knowledge.KnowledgeGeneration;
import com.sableos.core.knowledge.KnowledgeGenerationStatus;
import com.sableos.core.knowledge.KnowledgeIds;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import javax.sql.DataSource;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * 双方言 ChunkStore：JPA 管行，JdbcTemplate 管 FTS/tsvector 与向量扫描。
 *
 * <p>切代在单个 {@link Transactional} 内先 RETIRE 旧 ACTIVE、再 ACTIVE 目标、最后更新知识库指针；任一失败整体回滚。 生产热路径不含 {@code
 * synchronized}。
 */
public class JdbcKnowledgeChunkStore implements ChunkStore {

  private static final int DEFAULT_LIMIT = 20;
  private static final int GENERATION_ALLOCATION_ATTEMPTS = 5;

  private final KnowledgeBaseRepository knowledgeBases;
  private final KnowledgeGenerationRepository generations;
  private final KnowledgeDocumentRepository documents;
  private final KnowledgeChunkRepository chunks;
  private final KnowledgeEmbeddingRepository embeddings;
  private final JdbcTemplate jdbc;
  private final VectorIndexExtension vectorExtension;
  private final boolean postgres;
  private final ConcurrentHashMap<String, ReentrantLock> generationLocks =
      new ConcurrentHashMap<>();

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：JdbcTemplate 与 Spring Data 仓库均为容器注入的无状态协作者，本类不暴露字段或内部集合。"
              + "撤销条件：新增返回这些协作者或其内部状态的公开访问器。")
  public JdbcKnowledgeChunkStore(
      KnowledgeBaseRepository knowledgeBases,
      KnowledgeGenerationRepository generations,
      KnowledgeDocumentRepository documents,
      KnowledgeChunkRepository chunks,
      KnowledgeEmbeddingRepository embeddings,
      JdbcTemplate jdbc) {
    this(knowledgeBases, generations, documents, chunks, embeddings, jdbc, null);
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：JdbcTemplate 与 Spring Data 仓库均为容器注入的无状态协作者，本类不暴露字段或内部集合。"
              + "撤销条件：新增返回这些协作者或其内部状态的公开访问器。")
  public JdbcKnowledgeChunkStore(
      KnowledgeBaseRepository knowledgeBases,
      KnowledgeGenerationRepository generations,
      KnowledgeDocumentRepository documents,
      KnowledgeChunkRepository chunks,
      KnowledgeEmbeddingRepository embeddings,
      JdbcTemplate jdbc,
      VectorIndexExtension vectorExtension) {
    this.knowledgeBases = knowledgeBases;
    this.generations = generations;
    this.documents = documents;
    this.chunks = chunks;
    this.embeddings = embeddings;
    this.jdbc = jdbc;
    this.vectorExtension = vectorExtension;
    this.postgres = detectPostgres(jdbc);
  }

  @Override
  public KnowledgeBase createKnowledgeBase(KnowledgeBase knowledgeBase) {
    try {
      return toKnowledgeBase(knowledgeBases.saveAndFlush(toEntity(knowledgeBase)));
    } catch (DataIntegrityViolationException conflict) {
      throw new KnowledgeException(
          KnowledgeErrorCode.KNOWLEDGE_BASE_NAME_CONFLICT,
          "知识库名称已存在：" + knowledgeBase.name(),
          false,
          conflict);
    }
  }

  @Override
  public KnowledgeBase updateKnowledgeBase(KnowledgeBase knowledgeBase) {
    KnowledgeBaseEntity entity =
        knowledgeBases
            .findById(knowledgeBase.id())
            .orElseThrow(
                () ->
                    new KnowledgeException(
                        KnowledgeErrorCode.KNOWLEDGE_BASE_NOT_FOUND,
                        "知识库不存在：" + knowledgeBase.id()));
    fill(entity, knowledgeBase);
    return toKnowledgeBase(knowledgeBases.saveAndFlush(entity));
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public KnowledgeBase updateKnowledgeBaseMetadata(KnowledgeBase knowledgeBase) {
    int updated =
        knowledgeBases.updateMetadata(
            knowledgeBase.id(),
            knowledgeBase.name(),
            knowledgeBase.description(),
            knowledgeBase.chunkSize(),
            knowledgeBase.chunkOverlap(),
            knowledgeBase.status().name(),
            knowledgeBase.updatedAt());
    if (updated == 0) {
      throw new KnowledgeException(
          KnowledgeErrorCode.KNOWLEDGE_BASE_NOT_FOUND, "知识库不存在：" + knowledgeBase.id());
    }
    return findKnowledgeBase(knowledgeBase.id())
        .orElseThrow(
            () ->
                new KnowledgeException(
                    KnowledgeErrorCode.KNOWLEDGE_BASE_NOT_FOUND, "知识库不存在：" + knowledgeBase.id()));
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public boolean restoreMetadataIfUnchanged(
      String kbId, KnowledgeBase applied, KnowledgeBase previous, Instant updatedAt) {
    return knowledgeBases.restoreMetadataIfMatches(
            kbId,
            applied.name(),
            applied.description(),
            applied.chunkSize(),
            applied.chunkOverlap(),
            previous.name(),
            previous.description(),
            previous.chunkSize(),
            previous.chunkOverlap(),
            updatedAt)
        == 1;
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public boolean compareAndSetEmbedding(
      String kbId,
      EmbeddingConfiguration expected,
      EmbeddingConfiguration updated,
      Instant updatedAt) {
    return knowledgeBases.updateEmbeddingIfMatches(
            kbId,
            expected.provider(),
            expected.model(),
            expected.dimension(),
            updated.provider(),
            updated.model(),
            updated.dimension(),
            updatedAt)
        == 1;
  }

  @Override
  public Optional<KnowledgeBase> findKnowledgeBase(String kbId) {
    return knowledgeBases.findById(kbId).map(JdbcKnowledgeChunkStore::toKnowledgeBase);
  }

  @Override
  public Optional<KnowledgeBase> findKnowledgeBaseByName(String name) {
    return knowledgeBases.findByName(name).map(JdbcKnowledgeChunkStore::toKnowledgeBase);
  }

  @Override
  public List<KnowledgeBase> listKnowledgeBases() {
    return knowledgeBases.findAll().stream().map(JdbcKnowledgeChunkStore::toKnowledgeBase).toList();
  }

  @Override
  public Optional<KnowledgeDocument> findDocumentBySha256(String kbId, String sha256) {
    return documents.findByKbIdAndSha256(kbId, sha256).map(JdbcKnowledgeChunkStore::toDocument);
  }

  @Override
  public Optional<KnowledgeDocument> findDocument(String kbId, String documentId) {
    return documents.findByIdAndKbId(documentId, kbId).map(JdbcKnowledgeChunkStore::toDocument);
  }

  @Override
  public List<KnowledgeDocument> listDocuments(String kbId) {
    return documents.findByKbIdOrderByCreatedAtDesc(kbId).stream()
        .map(JdbcKnowledgeChunkStore::toDocument)
        .toList();
  }

  @Override
  public KnowledgeDocument saveDocument(KnowledgeDocument document) {
    try {
      return toDocument(documents.saveAndFlush(toEntity(document)));
    } catch (DataIntegrityViolationException conflict) {
      throw new KnowledgeException(
          KnowledgeErrorCode.DOCUMENT_DUPLICATE, "同一知识库内已存在相同 SHA-256 文档", false, conflict);
    }
  }

  @Override
  public KnowledgeDocument updateDocumentStatus(
      String documentId, KnowledgeDocumentStatus status, String errorSummary) {
    KnowledgeDocumentEntity entity =
        documents
            .findById(documentId)
            .orElseThrow(
                () ->
                    new KnowledgeException(
                        KnowledgeErrorCode.DOCUMENT_NOT_FOUND, "文档不存在：" + documentId));
    entity.setStatus((status == null ? KnowledgeDocumentStatus.PENDING : status).name());
    entity.setErrorSummary(errorSummary);
    entity.setUpdatedAt(Instant.now());
    return toDocument(documents.saveAndFlush(entity));
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public void deleteDocument(String kbId, String documentId) {
    KnowledgeDocumentEntity entity =
        documents
            .findByIdAndKbId(documentId, kbId)
            .orElseThrow(
                () ->
                    new KnowledgeException(
                        KnowledgeErrorCode.DOCUMENT_NOT_FOUND, "文档不存在：" + documentId));
    documents.delete(entity);
    documents.flush();
  }

  @Override
  public KnowledgeGeneration createGeneration(String kbId, Integer embeddingDim) {
    ReentrantLock lock = generationLocks.computeIfAbsent(kbId, ignored -> new ReentrantLock());
    lock.lock();
    try {
      for (int attempt = 1; attempt <= GENERATION_ALLOCATION_ATTEMPTS; attempt++) {
        long next =
            generations
                .findFirstByKbIdOrderByGenerationNoDesc(kbId)
                .map(existing -> existing.getGenerationNo() + 1)
                .orElse(1L);
        KnowledgeGenerationEntity entity = new KnowledgeGenerationEntity();
        entity.setId(KnowledgeIds.newGenerationId());
        entity.setKbId(kbId);
        entity.setGenerationNo(next);
        entity.setStatus(KnowledgeGenerationStatus.BUILDING.name());
        entity.setEmbeddingDim(embeddingDim);
        entity.setDocCount(0);
        entity.setChunkCount(0);
        entity.setCreatedAt(Instant.now());
        try {
          return toGeneration(generations.saveAndFlush(entity));
        } catch (DataIntegrityViolationException conflict) {
          if (attempt == GENERATION_ALLOCATION_ATTEMPTS) {
            throw new KnowledgeException(
                KnowledgeErrorCode.INDEX_BUILD_FAILED, "索引代编号分配冲突，请重试", true, conflict);
          }
        }
      }
      throw new KnowledgeException(KnowledgeErrorCode.INDEX_BUILD_FAILED, "索引代编号分配失败", true);
    } finally {
      lock.unlock();
    }
  }

  @Override
  public Optional<KnowledgeGeneration> findGeneration(String generationId) {
    return generations.findById(generationId).map(JdbcKnowledgeChunkStore::toGeneration);
  }

  @Override
  public List<KnowledgeGeneration> listGenerations(String kbId) {
    return generations.findByKbIdOrderByGenerationNoDesc(kbId).stream()
        .map(JdbcKnowledgeChunkStore::toGeneration)
        .toList();
  }

  @Override
  public Optional<KnowledgeGeneration> activeGeneration(String kbId) {
    return generations
        .findFirstByKbIdAndStatusOrderByGenerationNoDesc(
            kbId, KnowledgeGenerationStatus.ACTIVE.name())
        .map(JdbcKnowledgeChunkStore::toGeneration);
  }

  @Override
  public void saveChunks(List<KnowledgeChunk> values) {
    if (values == null || values.isEmpty()) {
      return;
    }
    chunks.saveAllAndFlush(values.stream().map(JdbcKnowledgeChunkStore::toEntity).toList());
  }

  @Override
  public List<KnowledgeChunk> listChunks(String generationId) {
    return chunks.findByGenerationIdOrderByDocPathAscChunkIndexAsc(generationId).stream()
        .map(JdbcKnowledgeChunkStore::toChunk)
        .toList();
  }

  @Override
  public void saveEmbedding(KnowledgeEmbedding embedding) {
    Integer existingDim = embeddingDimension(embedding.generationId()).orElse(null);
    if (existingDim != null && existingDim != embedding.embeddingDim()) {
      throw new KnowledgeException(
          KnowledgeErrorCode.EMBEDDING_DIMENSION_MISMATCH,
          "同一索引代禁止混存不同维度向量（已有 dim="
              + existingDim
              + "，本次 dim="
              + embedding.embeddingDim()
              + "）；请新建 STAGING 代全量重建",
          false);
    }
    KnowledgeEmbeddingEntity entity =
        embeddings.findById(embedding.chunkId()).orElseGet(KnowledgeEmbeddingEntity::new);
    entity.setChunkId(embedding.chunkId());
    entity.setKbId(embedding.kbId());
    entity.setGenerationId(embedding.generationId());
    entity.setEmbeddingDim(embedding.embeddingDim());
    entity.setVectorBlob(embedding.vector().toLittleEndianBytes());
    embeddings.saveAndFlush(entity);
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public void deleteEmbeddingsForGeneration(String generationId) {
    embeddings.deleteByGenerationId(generationId);
  }

  @Override
  public void markGenerationReady(
      String generationId, int docCount, int chunkCount, Integer embeddingDim) {
    KnowledgeGenerationEntity entity = requireGeneration(generationId);
    if (!KnowledgeGenerationStatus.ACTIVE.name().equals(entity.getStatus())) {
      entity.setStatus(KnowledgeGenerationStatus.READY.name());
    }
    entity.setDocCount(Math.max(0, docCount));
    entity.setChunkCount(Math.max(0, chunkCount));
    if (embeddingDim != null) {
      entity.setEmbeddingDim(embeddingDim);
    }
    entity.setErrorSummary(null);
    generations.saveAndFlush(entity);
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public void markGenerationFailed(String generationId, String errorSummary) {
    int updated = generations.markFailedIfNotActive(generationId, trim(errorSummary, 2000));
    if (updated == 0 && !generations.existsById(generationId)) {
      throw new KnowledgeException(KnowledgeErrorCode.INDEX_NOT_READY, "索引代不存在：" + generationId);
    }
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public void activateGeneration(
      String kbId, String generationId, String expectedActiveGenerationId) {
    KnowledgeGenerationEntity target = requireGeneration(generationId);
    if (!kbId.equals(target.getKbId())) {
      throw new KnowledgeException(KnowledgeErrorCode.INDEX_BUILD_FAILED, "索引代不属于目标知识库");
    }
    if (KnowledgeGenerationStatus.ACTIVE.name().equals(target.getStatus())) {
      return;
    }
    if (!KnowledgeGenerationStatus.READY.name().equals(target.getStatus())) {
      throw new KnowledgeException(
          KnowledgeErrorCode.INDEX_NOT_READY, "索引代尚未 READY，拒绝切换：" + generationId);
    }
    generations.retireOtherActive(kbId, generationId);
    target = requireGeneration(generationId);
    target.setStatus(KnowledgeGenerationStatus.ACTIVE.name());
    target.setActivatedAt(Instant.now());
    target.setErrorSummary(null);
    generations.saveAndFlush(target);

    int switched =
        expectedActiveGenerationId == null
            ? knowledgeBases.activateIfNoCurrent(kbId, generationId, Instant.now())
            : knowledgeBases.activateIfCurrent(
                kbId, generationId, expectedActiveGenerationId, Instant.now());
    if (switched == 0) {
      if (!knowledgeBases.existsById(kbId)) {
        throw new KnowledgeException(KnowledgeErrorCode.KNOWLEDGE_BASE_NOT_FOUND, "知识库不存在：" + kbId);
      }
      throw new KnowledgeException(
          KnowledgeErrorCode.INDEX_BUILD_FAILED, "索引代激活冲突：知识库 ACTIVE 指针已由其他写入更新，请基于最新代重试", true);
    }
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public void deleteKnowledgeBase(String kbId) {
    KnowledgeBaseEntity base =
        knowledgeBases
            .findById(kbId)
            .orElseThrow(
                () ->
                    new KnowledgeException(
                        KnowledgeErrorCode.KNOWLEDGE_BASE_NOT_FOUND, "知识库不存在：" + kbId));
    embeddings.deleteByKbId(kbId);
    chunks.deleteByKbId(kbId);
    documents.deleteByKbId(kbId);
    generations.deleteByKbId(kbId);
    knowledgeBases.delete(base);
    knowledgeBases.flush();
  }

  @Override
  public List<KeywordMatch> keywordSearch(String kbId, String query, int limit) {
    int effectiveLimit = limit <= 0 ? DEFAULT_LIMIT : limit;
    if (postgres) {
      List<KeywordMatch> matches = postgresKeyword(kbId, query, effectiveLimit);
      return matches.isEmpty() ? likeKeyword(kbId, query, effectiveLimit) : matches;
    }
    List<KeywordMatch> matches = sqliteKeyword(kbId, query, effectiveLimit);
    return matches.isEmpty() ? likeKeyword(kbId, query, effectiveLimit) : matches;
  }

  @Override
  public List<VectorMatch> vectorSearch(String kbId, EmbeddingVector query, int limit) {
    if (query == null) {
      return List.of();
    }
    int effectiveLimit = limit <= 0 ? DEFAULT_LIMIT : limit;
    Optional<KnowledgeBase> base = findKnowledgeBase(kbId);
    if (base.isEmpty() || base.get().activeGenerationId() == null) {
      return List.of();
    }
    String generationId = base.get().activeGenerationId();
    if (vectorExtension != null && vectorExtension.supports(kbId)) {
      return vectorExtension.search(kbId, generationId, query, effectiveLimit);
    }
    List<KnowledgeChunk> generationChunks = listChunks(generationId);
    Map<String, KnowledgeChunk> byId = new HashMap<>(Math.max(1, generationChunks.size() * 2));
    for (KnowledgeChunk chunk : generationChunks) {
      byId.put(chunk.id(), chunk);
    }
    List<VectorMatch> matches = new ArrayList<>();
    for (KnowledgeEmbeddingEntity embedding : embeddings.findByGenerationId(generationId)) {
      KnowledgeChunk chunk = byId.get(embedding.getChunkId());
      if (chunk == null || embedding.getEmbeddingDim() != query.dimension()) {
        continue;
      }
      EmbeddingVector vector = EmbeddingVector.fromLittleEndianBytes(embedding.getVectorBlob());
      if (vector.dimension() != query.dimension()) {
        continue;
      }
      matches.add(new VectorMatch(chunk, query.cosine(vector)));
    }
    matches.sort((left, right) -> Double.compare(right.rawScore(), left.rawScore()));
    return matches.size() <= effectiveLimit
        ? List.copyOf(matches)
        : List.copyOf(matches.subList(0, effectiveLimit));
  }

  @Override
  public Optional<Integer> embeddingDimension(String generationId) {
    Optional<KnowledgeGenerationEntity> generation = generations.findById(generationId);
    if (generation.isPresent() && generation.get().getEmbeddingDim() != null) {
      return Optional.of(generation.get().getEmbeddingDim());
    }
    return embeddings
        .findFirstByGenerationId(generationId)
        .map(KnowledgeEmbeddingEntity::getEmbeddingDim);
  }

  private List<KeywordMatch> sqliteKeyword(String kbId, String query, int limit) {
    String ftsQuery = ftsQuery(query);
    if (ftsQuery.isEmpty()) {
      return List.of();
    }
    String sql =
        "SELECT c.*, bm25(knowledge_chunks_fts) AS raw_score "
            + "FROM knowledge_chunks_fts f "
            + "JOIN knowledge_chunks c ON c.rowid = f.rowid "
            + "JOIN knowledge_bases kb ON kb.id = c.kb_id "
            + "WHERE f.kb_id = ? AND c.generation_id = kb.active_generation_id "
            + "AND knowledge_chunks_fts MATCH ? "
            + "ORDER BY raw_score LIMIT ?";
    try {
      return jdbc.query(
          sql,
          new Object[] {kbId, ftsQuery, limit},
          (rs, row) -> new KeywordMatch(toChunk(rs), -rs.getDouble("raw_score")));
    } catch (DataAccessException ignored) {
      return List.of();
    }
  }

  private List<KeywordMatch> postgresKeyword(String kbId, String query, int limit) {
    String sql =
        "SELECT c.*, ts_rank_cd(c.search_vector, plainto_tsquery('simple', ?)) AS raw_score "
            + "FROM knowledge_chunks c "
            + "JOIN knowledge_bases kb ON kb.id = c.kb_id "
            + "WHERE c.kb_id = ? AND c.generation_id = kb.active_generation_id "
            + "AND c.search_vector @@ plainto_tsquery('simple', ?) "
            + "ORDER BY raw_score DESC LIMIT ?";
    try {
      return jdbc.query(
          sql,
          new Object[] {query, kbId, query, limit},
          (rs, row) -> new KeywordMatch(toChunk(rs), rs.getDouble("raw_score")));
    } catch (DataAccessException ignored) {
      return List.of();
    }
  }

  @SuppressFBWarnings(
      value = "SQL_INJECTION_SPRING_JDBC",
      justification =
          "确认误报：SQL 只拼接固定数量的参数占位符，所有查询词均经 PreparedStatementSetter 绑定，不进入 SQL 文本。"
              + "撤销条件：任一查询值改为字符串拼接。")
  private List<KeywordMatch> likeKeyword(String kbId, String query, int limit) {
    List<String> parsedTerms = queryTerms(query);
    List<String> terms =
        parsedTerms.isEmpty() ? List.of(query == null ? "" : query.trim()) : parsedTerms;
    String sql =
        "SELECT c.* FROM knowledge_chunks c "
            + "JOIN knowledge_bases kb ON kb.id = c.kb_id "
            + "WHERE c.kb_id = ? AND c.generation_id = kb.active_generation_id AND ("
            + String.join(
                " OR ",
                java.util.Collections.nCopies(
                    terms.size(), "(LOWER(c.content) LIKE ? OR LOWER(c.heading_path) LIKE ?)"))
            + ") ORDER BY c.chunk_index LIMIT ?";
    try {
      return jdbc.query(
          sql,
          statement -> {
            int index = 1;
            statement.setString(index++, kbId);
            for (String term : terms) {
              String pattern = "%" + term.toLowerCase(Locale.ROOT) + "%";
              statement.setString(index++, pattern);
              statement.setString(index++, pattern);
            }
            statement.setInt(index, limit);
          },
          (rs, row) -> new KeywordMatch(toChunk(rs), 1.0d));
    } catch (DataAccessException failure) {
      throw new KnowledgeException(KnowledgeErrorCode.SEARCH_FAILED, "关键词检索失败", true, failure);
    }
  }

  private KnowledgeGenerationEntity requireGeneration(String generationId) {
    return generations
        .findById(generationId)
        .orElseThrow(
            () ->
                new KnowledgeException(
                    KnowledgeErrorCode.INDEX_NOT_READY, "索引代不存在：" + generationId));
  }

  private static boolean detectPostgres(JdbcTemplate jdbc) {
    try {
      DataSource dataSource = jdbc.getDataSource();
      if (dataSource == null) {
        return false;
      }
      try (var connection = dataSource.getConnection()) {
        return connection
            .getMetaData()
            .getDatabaseProductName()
            .toLowerCase(Locale.ROOT)
            .contains("postgres");
      }
    } catch (SQLException ignored) {
      return false;
    }
  }

  private static String ftsQuery(String query) {
    List<String> terms = queryTerms(query);
    if (terms.isEmpty()) {
      return "";
    }
    List<String> quoted = new ArrayList<>(terms.size());
    for (String term : terms) {
      quoted.add("\"" + term.replace("\"", "") + "\"");
    }
    return String.join(" OR ", quoted);
  }

  private static List<String> queryTerms(String query) {
    if (query == null || query.isBlank()) {
      return List.of();
    }
    Set<String> terms = new LinkedHashSet<>();
    String normalized = query.trim();
    StringBuilder word = new StringBuilder();
    for (int index = 0; index <= normalized.length(); index++) {
      boolean boundary =
          index == normalized.length()
              || (!Character.isLetterOrDigit(normalized.charAt(index))
                  && normalized.charAt(index) != '_');
      if (boundary) {
        if (word.length() > 0) {
          terms.add(word.toString());
          word.setLength(0);
        }
        if (terms.size() >= 8) {
          break;
        }
      } else {
        word.append(normalized.charAt(index));
      }
    }
    return List.copyOf(terms);
  }

  private static KnowledgeBase toKnowledgeBase(KnowledgeBaseEntity entity) {
    return new KnowledgeBase(
        entity.getId(),
        entity.getName(),
        entity.getDescription(),
        entity.getEmbeddingProvider(),
        entity.getEmbeddingModel(),
        entity.getEmbeddingDim(),
        entity.getChunkSize(),
        entity.getChunkOverlap(),
        entity.getActiveGenerationId(),
        parseBaseStatus(entity.getStatus()),
        entity.getCreatedAt(),
        entity.getUpdatedAt());
  }

  private static KnowledgeBaseEntity toEntity(KnowledgeBase value) {
    KnowledgeBaseEntity entity = new KnowledgeBaseEntity();
    fill(entity, value);
    return entity;
  }

  private static void fill(KnowledgeBaseEntity entity, KnowledgeBase value) {
    entity.setId(value.id());
    entity.setName(value.name());
    entity.setDescription(value.description());
    entity.setEmbeddingProvider(value.embeddingProvider());
    entity.setEmbeddingModel(value.embeddingModel());
    entity.setEmbeddingDim(value.embeddingDim());
    entity.setChunkSize(value.chunkSize());
    entity.setChunkOverlap(value.chunkOverlap());
    entity.setActiveGenerationId(value.activeGenerationId());
    entity.setStatus(value.status().name());
    entity.setCreatedAt(value.createdAt());
    entity.setUpdatedAt(value.updatedAt());
  }

  private static KnowledgeBaseStatus parseBaseStatus(String value) {
    try {
      return value == null ? KnowledgeBaseStatus.READY : KnowledgeBaseStatus.valueOf(value);
    } catch (IllegalArgumentException ignored) {
      return KnowledgeBaseStatus.READY;
    }
  }

  private static KnowledgeDocument toDocument(KnowledgeDocumentEntity entity) {
    return new KnowledgeDocument(
        entity.getId(),
        entity.getKbId(),
        entity.getPath(),
        entity.getTitle(),
        entity.getContentType(),
        entity.getSha256(),
        entity.getSizeBytes(),
        parseDocumentStatus(entity.getStatus()),
        entity.getErrorSummary(),
        entity.getCreatedAt(),
        entity.getUpdatedAt());
  }

  private static KnowledgeDocumentEntity toEntity(KnowledgeDocument value) {
    KnowledgeDocumentEntity entity = new KnowledgeDocumentEntity();
    entity.setId(value.id());
    entity.setKbId(value.kbId());
    entity.setPath(value.path());
    entity.setTitle(value.title());
    entity.setContentType(value.contentType());
    entity.setSha256(value.sha256());
    entity.setSizeBytes(value.sizeBytes());
    entity.setStatus(value.status().name());
    entity.setErrorSummary(value.errorSummary());
    entity.setCreatedAt(value.createdAt());
    entity.setUpdatedAt(value.updatedAt());
    return entity;
  }

  private static KnowledgeDocumentStatus parseDocumentStatus(String value) {
    try {
      return value == null
          ? KnowledgeDocumentStatus.PENDING
          : KnowledgeDocumentStatus.valueOf(value);
    } catch (IllegalArgumentException ignored) {
      return KnowledgeDocumentStatus.PENDING;
    }
  }

  private static KnowledgeGeneration toGeneration(KnowledgeGenerationEntity entity) {
    return new KnowledgeGeneration(
        entity.getId(),
        entity.getKbId(),
        entity.getGenerationNo(),
        parseGenerationStatus(entity.getStatus()),
        entity.getEmbeddingDim(),
        entity.getDocCount(),
        entity.getChunkCount(),
        entity.getErrorSummary(),
        entity.getCreatedAt(),
        entity.getActivatedAt());
  }

  private static KnowledgeGenerationStatus parseGenerationStatus(String value) {
    try {
      return value == null
          ? KnowledgeGenerationStatus.BUILDING
          : KnowledgeGenerationStatus.valueOf(value);
    } catch (IllegalArgumentException ignored) {
      return KnowledgeGenerationStatus.BUILDING;
    }
  }

  private static KnowledgeChunk toChunk(KnowledgeChunkEntity entity) {
    return new KnowledgeChunk(
        entity.getId(),
        entity.getKbId(),
        entity.getGenerationId(),
        entity.getDocId(),
        entity.getDocPath(),
        entity.getTitle(),
        entity.getHeadingPath(),
        entity.getChunkIndex(),
        entity.getStartLine(),
        entity.getEndLine(),
        entity.getStartPage(),
        entity.getEndPage(),
        entity.getContent(),
        entity.getTokenEstimate(),
        entity.getContentSha256());
  }

  private static KnowledgeChunkEntity toEntity(KnowledgeChunk value) {
    KnowledgeChunkEntity entity = new KnowledgeChunkEntity();
    entity.setId(value.id());
    entity.setKbId(value.kbId());
    entity.setGenerationId(value.generationId());
    entity.setDocId(value.docId());
    entity.setDocPath(value.docPath());
    entity.setTitle(value.title());
    entity.setHeadingPath(value.headingPath());
    entity.setChunkIndex(value.chunkIndex());
    entity.setStartLine(value.startLine());
    entity.setEndLine(value.endLine());
    entity.setStartPage(value.startPage());
    entity.setEndPage(value.endPage());
    entity.setContent(value.content());
    entity.setTokenEstimate(value.tokenEstimate());
    entity.setContentSha256(value.contentSha256());
    return entity;
  }

  private static KnowledgeChunk toChunk(ResultSet rs) throws SQLException {
    return new KnowledgeChunk(
        rs.getString("id"),
        rs.getString("kb_id"),
        rs.getString("generation_id"),
        rs.getString("doc_id"),
        rs.getString("doc_path"),
        rs.getString("title"),
        rs.getString("heading_path"),
        rs.getInt("chunk_index"),
        rs.getInt("start_line"),
        rs.getInt("end_line"),
        nullableInt(rs, "start_page"),
        nullableInt(rs, "end_page"),
        rs.getString("content"),
        rs.getInt("token_estimate"),
        rs.getString("content_sha256"));
  }

  private static Integer nullableInt(ResultSet rs, String column) throws SQLException {
    Object value = rs.getObject(column);
    return value == null ? null : ((Number) value).intValue();
  }

  private static String trim(String value, int max) {
    if (value == null) {
      return null;
    }
    return value.length() <= max ? value : value.substring(0, max);
  }
}
