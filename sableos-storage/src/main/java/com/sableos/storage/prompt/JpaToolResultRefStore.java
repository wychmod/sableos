package com.sableos.storage.prompt;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.prompt.ToolResultRef;
import com.sableos.core.prompt.ToolResultRefContent;
import com.sableos.core.prompt.ToolResultRefIds;
import com.sableos.core.prompt.ToolResultRefStatus;
import com.sableos.core.prompt.ToolResultRefStore;
import com.sableos.core.session.SessionMessage;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * {@link ToolResultRefStore} 的 JPA 实现（019 Phase 1）。
 *
 * <p><b>原文不篡改</b>：本类只登记引用行与派生缓存，绝不写 {@code sessions.messages_json} 或 {@code
 * tool_invocations.result_json}。回查顺序为派生缓存 → 原始会话历史（{@code message_index} 定位）→ 工具审计记录；派生缓存失效但原文可查时返回
 * {@link ToolResultRefStatus#FALLBACK_RAW_RECORD}，两者都不可查时返回 {@link ToolResultRefStatus#EXPIRED} /
 * {@link ToolResultRefStatus#UNAVAILABLE} 与可读原因。
 *
 * <p><b>跨会话隔离</b>：所有查询都带 {@code session_id} 条件；{@link #getOrCreate} 的幂等键是唯一约束 {@code (session_id,
 * message_index)}，同一条工具结果在多轮 ReAct 中复用同一 {@code refId}。
 */
public class JpaToolResultRefStore implements ToolResultRefStore {

  /** 未指定单次读取上限时的默认值（与端点 / 工具默认一致）。 */
  public static final int DEFAULT_MAX_CHARS = 20_000;

  private static final String STATUS_AVAILABLE = "AVAILABLE";
  private static final String STATUS_CACHE_EXPIRED = "CACHE_EXPIRED";
  private static final String STATUS_EXPIRED = "EXPIRED";
  private static final String STATUS_UNAVAILABLE = "UNAVAILABLE";

  /** 缓存形态：正文随引用行内联保存。 */
  private static final String STORAGE_INLINE = "INLINE_CACHE";

  /** 缓存形态：正文外置到 034 受管产物。 */
  private static final String STORAGE_ARTIFACT = "ARTIFACT_CACHE";

  private static final String REASON_CACHE_EXPIRED = "工具结果引用缓存已过期且原始记录已按保留策略清理";
  private static final String REASON_UNAVAILABLE = "原始工具返回记录不可访问或已不存在";

  private static final ObjectMapper MAPPER = new ObjectMapper();

  /** 外置缓存的正文长度下限：低于此值仍走内联，避免为小结果付文件与登记的代价。 */
  public static final int ARTIFACT_CACHE_MIN_CHARS = 4_096;

  private final ToolResultRefRepository repository;
  private final SessionHistoryReader historyReader;
  private final com.sableos.core.artifact.ArtifactContentReader artifactReader;
  private final com.sableos.core.prompt.ToolResultCachePublisher cachePublisher;

  /**
   * @param repository 引用表仓储
   * @param historyReader 原始会话历史读取（由 {@code JpaSessionManager} 或轻量实现提供）
   */
  public JpaToolResultRefStore(
      ToolResultRefRepository repository, SessionHistoryReader historyReader) {
    this(repository, historyReader, null);
  }

  /**
   * @param repository 引用表仓储
   * @param historyReader 原始会话历史读取（由 {@code JpaSessionManager} 或轻量实现提供）
   * @param artifactReader 034 外置派生缓存读取口（可为 null，表示只支持内联缓存）
   */
  public JpaToolResultRefStore(
      ToolResultRefRepository repository,
      SessionHistoryReader historyReader,
      com.sableos.core.artifact.ArtifactContentReader artifactReader) {
    this(repository, historyReader, artifactReader, null);
  }

  /**
   * @param repository 引用表仓储
   * @param historyReader 原始会话历史读取
   * @param artifactReader 034 外置派生缓存读取口（可为 null）
   * @param cachePublisher 034 外置派生缓存发布口（可为 null：全部走内联缓存）
   */
  public JpaToolResultRefStore(
      ToolResultRefRepository repository,
      SessionHistoryReader historyReader,
      com.sableos.core.artifact.ArtifactContentReader artifactReader,
      com.sableos.core.prompt.ToolResultCachePublisher cachePublisher) {
    this.repository = repository;
    this.historyReader = historyReader;
    this.artifactReader =
        artifactReader == null
            ? com.sableos.core.artifact.ArtifactContentReader.NONE
            : artifactReader;
    this.cachePublisher =
        cachePublisher == null
            ? com.sableos.core.prompt.ToolResultCachePublisher.NONE
            : cachePublisher;
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public ToolResultRef getOrCreate(CreateToolResultRefCommand command) {
    requireSession(command.sessionId());
    Optional<ToolResultRefEntity> existing =
        repository.findBySessionIdAndMessageIndex(command.sessionId(), command.messageIndex());
    if (existing.isPresent()) {
      return toRef(existing.get());
    }
    ToolResultRefEntity entity = new ToolResultRefEntity();
    // 必须复用调用方写进 snippetText 的同一个 refId，否则片段里的引用 ID 与行内引用不一致。
    entity.setRefId(
        command.refId() == null || command.refId().isBlank()
            ? ToolResultRefIds.newRefId()
            : command.refId());
    entity.setSessionId(command.sessionId());
    entity.setRunId(command.runId());
    entity.setToolInvocationId(command.toolInvocationId());
    entity.setToolCallId(command.toolCallId());
    entity.setMessageIndex(command.messageIndex());
    entity.setToolName(command.toolName() == null ? "" : command.toolName());
    String original = command.originalContent() == null ? "" : command.originalContent();
    entity.setOriginalChars(original.length());
    entity.setOriginalTokensEst(Math.max(0, command.originalTokensEst()));
    entity.setSnippetText(command.snippetText() == null ? "" : command.snippetText());
    entity.setContentSha256(sha256(original));
    String storageKind =
        command.storageKind() == null || command.storageKind().isBlank()
            ? STORAGE_INLINE
            : command.storageKind();
    String artifactId = command.artifactId();
    com.sableos.core.prompt.ToolResultCachePublisher.Prepared prepared = null;
    if (STORAGE_INLINE.equals(storageKind)) {
      // 019 生产端接线：超过阈值时先把正文写到受管根（不写库），登记推迟到主事务提交后。
      prepared = prepareExternal(entity.getRefId(), command, original);
      if (prepared != null) {
        storageKind = STORAGE_ARTIFACT;
        artifactId = prepared.artifactId();
      }
    }
    entity.setStorageKind(storageKind);
    if (STORAGE_ARTIFACT.equals(storageKind)) {
      // 外置派生缓存：正文只在受管文件里，派生缓存列留空，回查走 034 读取门禁。
      entity.setArtifactId(artifactId);
      entity.setCachedContent(null);
    } else {
      entity.setCachedContent(original);
    }
    entity.setStatus(STATUS_AVAILABLE);
    entity.setCreatedAt(Instant.now());
    entity.setExpiresAt(command.expiresAt());
    entity.insertAsNew();
    try {
      repository.saveAndFlush(entity);
    } catch (RuntimeException conflict) {
      // 并发登记同一条结果：唯一约束挡住第二次插入，回查已存在的行复用同一 refId。
      // 这里不删刚写的文件：同一 refId 共用同一存储键，删除会破坏赢家已登记的产物。
      return repository
          .findBySessionIdAndMessageIndex(command.sessionId(), command.messageIndex())
          .map(JpaToolResultRefStore::toRef)
          .orElseThrow(() -> conflict);
    }
    scheduleRegistration(prepared);
    return toRef(entity);
  }

  @Override
  @Transactional(readOnly = true)
  public List<ToolResultRef> listBySession(String sessionId) {
    requireSession(sessionId);
    return repository.findBySessionIdOrderByCreatedAtDesc(sessionId).stream()
        .map(JpaToolResultRefStore::toRef)
        .toList();
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<ToolResultRef> find(String sessionId, String refId) {
    if (sessionId == null || sessionId.isBlank() || refId == null || refId.isBlank()) {
      return Optional.empty();
    }
    return repository.findBySessionIdAndRefId(sessionId, refId).map(JpaToolResultRefStore::toRef);
  }

  @Override
  // 读取外置缓存会申请并释放 READ 保护引用（写引用表），因此不能声明 readOnly：
  // PostgreSQL 的只读事务会直接拒绝 INSERT，端点会退化成 500。
  @Transactional(rollbackFor = Exception.class)
  public Optional<ToolResultRefContent> readContent(
      String sessionId, String refId, int offsetChars, int maxChars) {
    if (sessionId == null || sessionId.isBlank() || refId == null || refId.isBlank()) {
      return Optional.empty();
    }
    Optional<ToolResultRefEntity> found = repository.findBySessionIdAndRefId(sessionId, refId);
    if (found.isEmpty()) {
      // 引用不存在或属于其他会话：两者同样返回空，绝不泄露跨会话存在性。
      return Optional.empty();
    }
    ToolResultRefEntity entity = found.get();
    ToolResultRef metadata = toRef(entity);
    String original = resolveOriginal(entity);
    if (original != null) {
      ToolResultRefStatus status =
          STATUS_CACHE_EXPIRED.equals(entity.getStatus())
              ? ToolResultRefStatus.FALLBACK_RAW_RECORD
              : ToolResultRefStatus.AVAILABLE;
      return Optional.of(page(metadata, status, original, offsetChars, maxChars, null));
    }
    ToolResultRefStatus status =
        expired(entity) ? ToolResultRefStatus.EXPIRED : ToolResultRefStatus.UNAVAILABLE;
    String reason =
        status == ToolResultRefStatus.EXPIRED ? REASON_CACHE_EXPIRED : REASON_UNAVAILABLE;
    return Optional.of(
        new ToolResultRefContent(
            metadata,
            status,
            null,
            Math.max(0, offsetChars),
            0,
            entity.getOriginalChars(),
            false,
            reason));
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public int markCacheExpiredByArtifactId(String artifactId) {
    if (artifactId == null || artifactId.isBlank()) {
      return 0;
    }
    return repository.markCacheExpiredByArtifactId(artifactId);
  }

  /**
   * 把超阈值正文写成受管文件（不写数据库）。
   *
   * <p>失败一律退回内联缓存：派生缓存是加速手段，不能让 019 的主链路因它失败。
   */
  private com.sableos.core.prompt.ToolResultCachePublisher.Prepared prepareExternal(
      String refId, CreateToolResultRefCommand command, String original) {
    if (cachePublisher == com.sableos.core.prompt.ToolResultCachePublisher.NONE
        || original.length() < ARTIFACT_CACHE_MIN_CHARS) {
      return null;
    }
    try {
      return cachePublisher.prepare(
          new com.sableos.core.prompt.ToolResultCachePublisher.PublishRequest(
              refId, command.sessionId(), command.runId(), original));
    } catch (RuntimeException publishFailure) {
      return null;
    }
  }

  /**
   * 提交后登记外置产物；回滚则删掉刚写的文件。
   *
   * <p>不能在当前事务里登记：SQLite {@code IMMEDIATE} 写锁下开第二个事务会等到 {@code busy_timeout} 后失败。
   */
  private void scheduleRegistration(
      com.sableos.core.prompt.ToolResultCachePublisher.Prepared prepared) {
    if (prepared == null) {
      return;
    }
    if (!TransactionSynchronizationManager.isSynchronizationActive()) {
      registerOrDiscard(prepared);
      return;
    }
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            registerOrDiscard(prepared);
          }

          @Override
          public void afterCompletion(int status) {
            if (status != TransactionSynchronization.STATUS_COMMITTED) {
              // 引用行没提交：本次写的文件确定无人引用，删掉避免孤儿。
              cachePublisher.discard(prepared);
            }
          }
        });
  }

  /** 只有「确定未登记」才删文件：存储键被既有登记占用时文件归属他人，不能删。 */
  private void registerOrDiscard(
      com.sableos.core.prompt.ToolResultCachePublisher.Prepared prepared) {
    if (cachePublisher.register(prepared)
        == com.sableos.core.prompt.ToolResultCachePublisher.RegistrationOutcome.FAILED) {
      cachePublisher.discard(prepared);
    }
  }

  /** 派生缓存（且未过期）优先；外置缓存次之；否则回退原始会话历史；都不可得返回 null。 */
  private String resolveOriginal(ToolResultRefEntity entity) {
    if (STATUS_AVAILABLE.equals(entity.getStatus())
        && entity.getCachedContent() != null
        && !expired(entity)) {
      return entity.getCachedContent();
    }
    String external = readExternal(entity);
    if (external != null) {
      return external;
    }
    return historyReader
        .readMessageContent(entity.getSessionId(), entity.getMessageIndex())
        .filter(content -> !content.isEmpty())
        .orElse(null);
  }

  /**
   * 读取 034 外置派生缓存。
   *
   * <p>只在引用仍按可用状态登记时读取：已标 {@code CACHE_EXPIRED} 的引用直接回退原始记录，避免清理后又「复活」一份缓存。
   */
  private String readExternal(ToolResultRefEntity entity) {
    if (entity.getArtifactId() == null
        || entity.getArtifactId().isBlank()
        || !STATUS_AVAILABLE.equals(entity.getStatus())) {
      return null;
    }
    return artifactReader
        .read(
            entity.getArtifactId(),
            new com.sableos.core.artifact.ArtifactReference(
                com.sableos.core.artifact.ReferenceKind.READ,
                entity.getRefId(),
                entity.getSessionId()))
        .filter(content -> !content.isEmpty())
        .orElse(null);
  }

  /**
   * 派生缓存是否已过保留期。
   *
   * <p>到期 + 缓存副本已被清理（{@code cached_content} 为空）才构成「过期」——只到期但副本仍在的引用按可用处理
   * （FR-003：派生缓存失效不应连累已经拿到手的副本）；从未设置 {@code expires_at} 表示不设缓存过期。
   */
  private static boolean expired(ToolResultRefEntity entity) {
    return entity.getExpiresAt() != null
        && entity.getExpiresAt().isBefore(Instant.now())
        && entity.getCachedContent() == null;
  }

  private static ToolResultRefContent page(
      ToolResultRef metadata,
      ToolResultRefStatus status,
      String original,
      int offsetChars,
      int maxChars,
      String reason) {
    int total = original.length();
    int offset = Math.max(0, Math.min(offsetChars, total));
    int limit = maxChars <= 0 ? DEFAULT_MAX_CHARS : maxChars;
    int end = Math.min(total, offset + limit);
    String piece = original.substring(offset, end);
    return new ToolResultRefContent(
        metadata, status, piece, offset, piece.length(), total, end < total, reason);
  }

  private static void requireSession(String sessionId) {
    if (sessionId == null || sessionId.isBlank()) {
      throw new IllegalArgumentException("sessionId 不能为空");
    }
  }

  private static ToolResultRef toRef(ToolResultRefEntity entity) {
    return new ToolResultRef(
        entity.getRefId(),
        entity.getSessionId(),
        entity.getRunId(),
        entity.getToolInvocationId(),
        entity.getToolCallId(),
        entity.getMessageIndex(),
        entity.getToolName(),
        entity.getOriginalChars(),
        entity.getOriginalTokensEst(),
        entity.getSnippetText(),
        entity.getContentSha256(),
        entity.getStorageKind(),
        entity.getArtifactId(),
        parseStatus(entity.getStatus()),
        entity.getCreatedAt(),
        entity.getExpiresAt());
  }

  private static ToolResultRefStatus parseStatus(String value) {
    if (STATUS_CACHE_EXPIRED.equals(value)) {
      return ToolResultRefStatus.FALLBACK_RAW_RECORD;
    }
    if (STATUS_EXPIRED.equals(value)) {
      return ToolResultRefStatus.EXPIRED;
    }
    if (STATUS_UNAVAILABLE.equals(value)) {
      return ToolResultRefStatus.UNAVAILABLE;
    }
    return ToolResultRefStatus.AVAILABLE;
  }

  private static String sha256(String content) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] hash = digest.digest(content.getBytes(StandardCharsets.UTF_8));
      StringBuilder hex = new StringBuilder(hash.length * 2);
      for (byte value : hash) {
        hex.append(Character.forDigit((value >> 4) & 0xF, 16));
        hex.append(Character.forDigit(value & 0xF, 16));
      }
      return hex.toString();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 不可用", e);
    }
  }

  /**
   * 原始会话历史的读取口（依赖倒置）：回查原文时按 {@code (sessionId, messageIndex)} 定位该条工具结果。
   *
   * <p>默认实现由 {@code JpaSessionManager} 提供；轻量装配（单测、无会话存储）可传空实现，此时引用只能读派生缓存。
   */
  @FunctionalInterface
  public interface SessionHistoryReader {

    /**
     * 读取指定会话历史下标处的消息正文。
     *
     * @param sessionId 会话标识
     * @param messageIndex 0-based 历史下标
     * @return 消息正文；会话不存在、下标越界或该条不是 TOOL 消息时返回空
     */
    Optional<String> readMessageContent(String sessionId, int messageIndex);
  }

  /** 回退读取会话历史里的原始工具结果文本（供 {@code JpaSessionManager} 装配时复用）。 */
  public static Optional<String> readToolMessageFromJson(String messagesJson, int messageIndex) {
    if (messagesJson == null || messagesJson.isBlank() || messageIndex < 0) {
      return Optional.empty();
    }
    try {
      List<SessionMessage> messages =
          MAPPER.readValue(messagesJson, new TypeReference<List<SessionMessage>>() {});
      if (messageIndex >= messages.size()) {
        return Optional.empty();
      }
      SessionMessage message = messages.get(messageIndex);
      if (message.role() != com.sableos.core.session.MessageRole.TOOL) {
        return Optional.empty();
      }
      return Optional.ofNullable(message.content());
    } catch (JsonProcessingException e) {
      return Optional.empty();
    }
  }
}
