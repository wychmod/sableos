package com.sableos.storage;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.security.DefaultAccessAuthorizer;
import com.sableos.core.security.Principal;
import com.sableos.core.security.SessionVisibility;
import com.sableos.core.session.InvalidSessionCursorException;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionCursorCodec;
import com.sableos.core.session.SessionListItem;
import com.sableos.core.session.SessionManager;
import com.sableos.core.session.SessionManager.OpenIntent;
import com.sableos.core.session.SessionMessage;
import com.sableos.core.session.SessionPage;
import com.sableos.core.session.SessionQuery;
import com.sableos.storage.prompt.JpaToolResultRefStore;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.orm.jpa.JpaSystemException;

/**
 * {@link SessionManager} 的 JPA 实现（18 节）：会话身份与跨重启持久化的落地。
 *
 * <p>{@code session_id} 拼接（{@code channel:user:profile}）只发生在 {@link SessionManager#sessionId}
 * 一处（不变量 H4④）—— 本类只调用它、绝不另行拼接。对话历史整体 JSON 序列化存 {@code messages_json} 一列，核心阶段不按条拆表（research D-05）。
 *
 * <p>领域 {@link Session} ↔ {@link SessionEntity} 的映射收口在 {@link #restore} 与 {@link #save}（research
 * D-03/D-04）。
 */
public class JpaSessionManager
    implements SessionManager, JpaToolResultRefStore.SessionHistoryReader {

  private static final String STATUS_ARCHIVED = "archived";

  /** 030：试跑临时会话渠道（与 {@code PreflightSessions.CHANNEL} 同值）。 */
  private static final String PREFLIGHT_CHANNEL = "preflight";

  /** 059：评测临时会话渠道（与 {@code EvalRuns.CHANNEL} 同值）；与试跑会话一样从普通列表排除。 */
  private static final String EVAL_CHANNEL = "eval";

  /** 主键/唯一约束冲突的文案片段（统一转小写比较）。驱动不带 SQLState 时只能靠消息分辨， 不能把 NOT NULL / CHECK 之类的失败当成「行已存在」。 */
  private static final String PRIMARY_KEY_CONFLICT = "primary key";

  private static final String PRIMARY_KEY_COMPACT = "primarykey";

  private static final String UNIQUE_CONSTRAINT_CONFLICT = "unique constraint";

  private static final String DUPLICATE_KEY = "duplicate key";

  private static final String DUPLICATE_ENTRY = "duplicate entry";

  private static final String NO_ALLOWED_AGENT = "__none__";

  private final SessionRepository repository;
  private final ReentrantLock sqliteInsertLock;
  private final ObjectMapper mapper;
  private final SessionCursorCodec cursorCodec;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "The repository is a shared Spring proxy, used for database access and never exposed.")
  public JpaSessionManager(SessionRepository repository) {
    this(repository, new SessionCursorCodec());
  }

  public JpaSessionManager(SessionRepository repository, SessionCursorCodec cursorCodec) {
    this(repository, cursorCodec, false);
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "The repository is a shared Spring proxy, used for database access and never exposed.")
  public JpaSessionManager(
      SessionRepository repository, SessionCursorCodec cursorCodec, boolean sqlite) {
    this.sqliteInsertLock = sqlite ? new ReentrantLock(true) : null;
    this.repository = repository;
    this.cursorCodec = cursorCodec == null ? new SessionCursorCodec() : cursorCodec;
    // 对未知字段宽容：SessionMessage 未来增字段时，旧行回读不因多/少字段炸（forward-compat）。
    this.mapper =
        new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
  }

  /**
   * 已有行直接返回；没有则先插，主键冲突再回查。
   *
   * <p>不加 {@code @Transactional}：{@code saveAndFlush} 自己的事务在主键冲突时回滚。若本方法再包一层事务，插入失败会把外层标成
   * rollback-only，捕获后再 {@code findById} 也会在提交时失败。也不用 {@code synchronized}：里面有 JDBC，JDK 21
   * 会把虚拟线程钉在载体线程上。
   *
   * <p>先读再插仍有窗口，靠冲突回查收口。PostgreSQL 把主键冲突翻成 {@link DataIntegrityViolationException}；本仓库默认的 SQLite 不带
   * SQLState，Hibernate 把它翻成 {@link JpaSystemException}。两种都先确认是主键/唯一约束冲突再回查，NOT NULL 等其它完整性失败原样抛出。
   */
  @Override
  public Session getOrCreate(String channel, String userId, String profileName) {
    String id = SessionManager.sessionId(channel, userId, profileName);
    Optional<SessionEntity> existing = repository.findById(id);
    if (existing.isPresent()) {
      return restore(existing.get());
    }
    SessionEntity entity = newActiveRow(id, channel, userId, profileName);
    entity.insertAsNew();
    try {
      // 必须 flush，否则约束异常要拖到事务提交才抛，这里捕获不到。
      repository.saveAndFlush(entity);
      return restore(repository.findById(id).orElseThrow());
    } catch (DataIntegrityViolationException e) {
      if (!isDuplicateSession(e)) {
        throw e;
      }
      return reloadAfterConflict(id, e);
    } catch (JpaSystemException e) {
      if (!isDuplicateSession(e)) {
        throw e;
      }
      return reloadAfterConflict(id, e);
    }
  }

  private Session reloadAfterConflict(String id, RuntimeException error) {
    return repository
        .findById(id)
        .map(this::restore)
        .orElseThrow(() -> new IllegalStateException("会话创建冲突但回查不到: " + id, error));
  }

  /** 只认主键 / 唯一约束冲突，避免把 NOT NULL 之类的失败当成「行已存在」。 */
  private static boolean isDuplicateSession(Throwable error) {
    for (Throwable current = error; current != null; current = current.getCause()) {
      if (mentionsDuplicateKey(current.getMessage())) {
        return true;
      }
    }
    return false;
  }

  private static boolean mentionsDuplicateKey(String message) {
    if (message == null) {
      return false;
    }
    String lower = message.toLowerCase(Locale.ROOT);
    return lower.contains(PRIMARY_KEY_CONFLICT)
        || lower.contains(PRIMARY_KEY_COMPACT)
        || lower.contains(UNIQUE_CONSTRAINT_CONFLICT)
        || lower.contains(DUPLICATE_KEY)
        || lower.contains(DUPLICATE_ENTRY);
  }

  /** 一条尚未落库的活动会话行。时间戳在插入前写好，避免只靠 {@code @PrePersist} 填出调用方看不见的值。 */
  private static SessionEntity newActiveRow(
      String id, String channel, String userId, String profileName) {
    SessionEntity entity = new SessionEntity();
    entity.setSessionId(id);
    entity.setChannel(channel);
    entity.setUserId(userId);
    entity.setProfileName(profileName);
    entity.setMessagesJson("[]");
    entity.setStatus("active");
    Instant now = SessionCursorCodec.normalizeToMillis(Instant.now());
    entity.setCreatedAt(now);
    entity.setLastActiveAt(now);
    return entity;
  }

  @Override
  public Session open(String channel, String userId, String profileName, OpenIntent intent) {
    if (intent == null || intent == OpenIntent.STICKY) {
      return getOrCreate(channel, userId, profileName);
    }
    if (intent == OpenIntent.NEW) {
      return openNew(channel, userId, profileName, null, SessionVisibility.UNPROTECTED);
    }
    String id = SessionManager.sessionId(channel, userId, profileName);
    Optional<SessionEntity> existing = repository.findById(id);
    if (existing.isEmpty()) {
      return getOrCreate(channel, userId, profileName);
    }
    if (!STATUS_ARCHIVED.equals(existing.get().getStatus())) {
      return restore(existing.get());
    }
    return openNew(channel, userId, profileName, null, SessionVisibility.UNPROTECTED);
  }

  @Override
  public Session openOwned(
      String channel,
      String userId,
      String profileName,
      OpenIntent intent,
      String ownerPrincipalId,
      SessionVisibility visibility) {
    SessionVisibility effective = visibility == null ? SessionVisibility.UNPROTECTED : visibility;
    if (effective == SessionVisibility.PROTECTED && blank(ownerPrincipalId)) {
      throw new IllegalArgumentException("受保护会话必须有属主");
    }
    if (intent == OpenIntent.NEW) {
      return openNew(channel, userId, profileName, ownerPrincipalId, effective);
    }
    Session session = open(channel, userId, profileName, intent);
    SessionEntity entity = repository.findById(session.id()).orElseThrow();
    if (!blank(ownerPrincipalId) && blank(entity.getOwnerPrincipalId())) {
      entity.setOwnerPrincipalId(ownerPrincipalId);
      entity.setVisibility(effective.dbValue());
      repository.save(entity);
    }
    return restore(repository.findById(session.id()).orElseThrow());
  }

  @Override
  public Optional<Session> bindOwnerIfAbsent(String sessionId, String ownerPrincipalId) {
    if (ownerPrincipalId == null || ownerPrincipalId.isBlank()) {
      return get(sessionId);
    }
    SessionEntity entity = repository.findById(sessionId).orElse(null);
    if (entity == null) {
      return Optional.empty();
    }
    if (entity.getOwnerPrincipalId() == null || entity.getOwnerPrincipalId().isBlank()) {
      entity.setOwnerPrincipalId(ownerPrincipalId);
      entity.setVisibility(SessionVisibility.PROTECTED.dbValue());
      repository.save(entity);
    }
    return Optional.of(restore(entity));
  }

  @Override
  public Optional<Session> ensureSharedOwner(String sessionId, String sharedOwnerId) {
    if (sharedOwnerId == null || sharedOwnerId.isBlank()) {
      throw new IllegalArgumentException("共享属主不能为空");
    }
    SessionEntity entity = repository.findById(sessionId).orElse(null);
    if (entity == null) {
      return Optional.empty();
    }
    // 018 早期版本可能已把固定会话绑给某个真实用户；这里必须覆盖而不是「只填空值」，否则那个用户会继续独占。
    if (!sharedOwnerId.equals(entity.getOwnerPrincipalId())
        || !SessionVisibility.PROTECTED.dbValue().equals(entity.getVisibility())) {
      entity.setOwnerPrincipalId(sharedOwnerId);
      entity.setVisibility(SessionVisibility.PROTECTED.dbValue());
      repository.save(entity);
    }
    return Optional.of(restore(entity));
  }

  /** 023：创建工单专属子会话（继承父属主与可见性），标识经唯一拼接点生成，绝不改既有会话行。 */
  @Override
  public Session createChildSession(
      String channel,
      String userId,
      String targetProfileName,
      String workOrderId,
      String ownerPrincipalId,
      SessionVisibility visibility) {
    SessionVisibility effective = visibility == null ? SessionVisibility.UNPROTECTED : visibility;
    if (effective == SessionVisibility.PROTECTED && blank(ownerPrincipalId)) {
      throw new IllegalArgumentException("受保护会话必须有属主");
    }
    String id = SessionManager.childSessionId(channel, userId, targetProfileName, workOrderId);
    Optional<SessionEntity> existing = repository.findById(id);
    if (existing.isPresent()) {
      return restore(existing.get());
    }
    SessionEntity entity = newActiveRow(id, channel, userId, targetProfileName);
    if (!blank(ownerPrincipalId)) {
      entity.setOwnerPrincipalId(ownerPrincipalId);
      entity.setVisibility(effective.dbValue());
    }
    entity.insertAsNew();
    try {
      repository.saveAndFlush(entity);
      return restore(repository.findById(id).orElseThrow());
    } catch (DataIntegrityViolationException e) {
      if (!isDuplicateSession(e)) {
        throw e;
      }
      return reloadAfterConflict(id, e);
    } catch (JpaSystemException e) {
      if (!isDuplicateSession(e)) {
        throw e;
      }
      return reloadAfterConflict(id, e);
    }
  }

  /** 显式新开时一次写入空历史、可见性和属主，避免在两次提交之间暴露无属主的会话。 */
  private Session openNew(
      String channel,
      String userId,
      String profileName,
      String ownerPrincipalId,
      SessionVisibility visibility) {
    String id =
        SessionManager.sessionId(channel, userId, profileName, UUID.randomUUID().toString());
    SessionEntity row = newActiveRow(id, channel, userId, profileName);
    row.setVisibility(visibility.dbValue());
    if (!blank(ownerPrincipalId)) {
      row.setOwnerPrincipalId(ownerPrincipalId);
    }
    row.insertAsNew();
    return restore(insertNewSession(row));
  }

  private SessionEntity insertNewSession(SessionEntity row) {
    // SQLite 同时只容许一个写事务。在申请连接前排队，避免并发创建时各连接反复退避。
    // 跨进程互斥仍由数据库保证，PostgreSQL 保留并发写入。
    if (sqliteInsertLock == null) {
      return repository.saveAndFlush(row);
    }
    sqliteInsertLock.lock();
    try {
      return repository.saveAndFlush(row);
    } finally {
      sqliteInsertLock.unlock();
    }
  }

  @Override
  public Optional<Session> get(String sessionId) {
    return repository.findById(sessionId).map(this::restore);
  }

  /**
   * 019：工具结果引用回查原文时，按 {@code (sessionId, messageIndex)} 读取原始会话历史里的那条 TOOL 消息。
   *
   * <p>只读、不修改任何行；会话不存在或下标越界返回空，由引用层转成可识别的不可用状态。
   */
  @Override
  public Optional<String> readMessageContent(String sessionId, int messageIndex) {
    if (sessionId == null || sessionId.isBlank()) {
      return Optional.empty();
    }
    return repository
        .findById(sessionId)
        .flatMap(
            entity ->
                com.sableos.storage.prompt.JpaToolResultRefStore.readToolMessageFromJson(
                    entity.getMessagesJson(), messageIndex));
  }

  @Override
  public boolean archive(String sessionId) {
    SessionEntity entity = repository.findById(sessionId).orElse(null);
    if (entity == null) {
      return false;
    }
    entity.setStatus(STATUS_ARCHIVED);
    // 首次归档才写时间；重复归档保持原值（幂等，便于审计追溯第一次归档时刻）
    if (entity.getArchivedAt() == null) {
      entity.setArchivedAt(Instant.now());
    }
    repository.save(entity);
    return true;
  }

  @Override
  public List<Session> listRecent(int limit, String status) {
    if (limit <= 0) {
      return List.of();
    }
    // 过滤与截断都下推到 SQL：先按状态筛、再按活跃时间倒序取前 N。
    // 若改成「取前 N 条再在内存里过滤」，归档一多，?status=archived 就会返回不足 N 条（数量被未命中过滤的行吃掉）。
    Pageable page = PageRequest.of(0, limit, Sort.by(Sort.Direction.DESC, "lastActiveAt"));
    List<SessionEntity> rows =
        (status == null || status.isBlank())
            ? repository.findAll(page).getContent()
            : repository.findByStatus(status, page);
    return rows.stream().map(this::restore).toList();
  }

  @Override
  public List<Session> listRecentVisible(int limit, String status, Principal principal) {
    if (limit <= 0) {
      return List.of();
    }
    boolean admin = principal != null && principal.isAdmin();
    String owner = principal == null || principal.id() == null ? "" : principal.id();
    String wanted = status == null ? "" : status;
    Pageable page = PageRequest.of(0, limit, Sort.by(Sort.Direction.DESC, "lastActiveAt"));
    // 030：试跑临时会话只经试跑报告入口按归属查询，普通列表一律排除。
    return repository
        .findVisible(wanted, owner, admin, PREFLIGHT_CHANNEL, EVAL_CHANNEL, page)
        .stream()
        .map(this::restore)
        .toList();
  }

  /**
   * 026：会话搜索与 Keyset 分页。
   *
   * <p>游标先做语法、指纹与 TTL 校验，再用主键 O(1) 回查锚点会话：会话被删、活跃时间漂移或当前主体已无权查看，都视为失效。 任何游标失败都在查询前终止，零写入、零隐式创建。
   */
  @Override
  public SessionPage search(SessionQuery query, Principal principal) {
    SessionQuery effective =
        query == null ? SessionQuery.firstPage(SessionQuery.DEFAULT_LIMIT) : query;
    Principal current = principal == null ? Principal.ANONYMOUS : principal;
    SessionCursorCodec.DecodedCursor decoded = null;
    Instant cursorLastActive = null;
    if (effective.cursor() != null) {
      decoded = cursorCodec.decode(effective.cursor(), effective, current);
      SessionEntity anchor = repository.findById(decoded.sessionId()).orElse(null);
      if (anchor == null
          || !SessionCursorCodec.normalizeToMillis(anchor.getLastActiveAt())
              .equals(SessionCursorCodec.normalizeToMillis(decoded.lastActiveAt()))
          || !DefaultAccessAuthorizer.visible(current, restore(anchor))) {
        throw new InvalidSessionCursorException("游标锚点已失效");
      }
      // 游标载荷只保存毫秒，但 Keyset 必须与 SQL 的原始排序键一致：直接使用锚点行落库时的完整时间，
      // 这样 PostgreSQL 既有行的微秒残留、以及同一毫秒内的多行都不会被 < 条件跳过。
      cursorLastActive = anchor.getLastActiveAt();
    }
    String owner = current.isAuthenticated() && current.id() != null ? current.id() : "";
    Set<String> allowedAgents =
        current.isAdmin() || current.allowedAgents().isEmpty()
            ? Set.of(NO_ALLOWED_AGENT)
            : new LinkedHashSet<>(current.allowedAgents());
    String keyword =
        effective.keyword() == null
            ? null
            : "%" + escapeLike(effective.keyword().toLowerCase(Locale.ROOT)) + "%";
    Pageable page = PageRequest.of(0, effective.limit() + 1);
    List<SessionEntity> rows =
        repository.search(
            owner,
            current.isAdmin(),
            allowedAgents,
            PREFLIGHT_CHANNEL,
            EVAL_CHANNEL,
            effective.profileName(),
            effective.status(),
            effective.activeAfter(),
            effective.activeBefore(),
            keyword,
            decoded != null,
            cursorLastActive,
            decoded == null ? null : decoded.sessionId(),
            page);
    boolean hasMore = rows.size() > effective.limit();
    List<SessionEntity> pageRows = hasMore ? rows.subList(0, effective.limit()) : rows;
    List<SessionListItem> items = pageRows.stream().map(this::toListItem).toList();
    String nextCursor = null;
    if (hasMore && !items.isEmpty()) {
      SessionListItem last = items.get(items.size() - 1);
      nextCursor = cursorCodec.encode(effective, current, last.lastActiveAt(), last.id());
    }
    return new SessionPage(items, nextCursor, hasMore, effective.limit());
  }

  private SessionListItem toListItem(SessionEntity entity) {
    return new SessionListItem(
        entity.getSessionId(),
        entity.getProfileName(),
        entity.getChannel(),
        entity.getUserId(),
        entity.getStatus(),
        entity.getCreatedAt(),
        entity.getLastActiveAt(),
        readMessages(entity.getMessagesJson()).size(),
        entity.getOwnerPrincipalId(),
        SessionVisibility.fromDb(entity.getVisibility()));
  }

  private static String escapeLike(String value) {
    return value.replace("!", "!!").replace("%", "!%").replace("_", "!_");
  }

  @Override
  public void save(Session session) {
    // sableos 的领域 Session 自带 channel/userId/status/createdAt（比 oryxos 的瘦 Session 富），
    // 故 save 做 upsert：命中既有行只更新易变列，未命中则从 Session 补全整行插入——
    // AgentService.process 保存路径无需强制先 getOrCreate（更健壮，且 L17 直接构造 Session 的调用方不破）。
    SessionEntity entity = repository.findById(session.id()).orElse(null);
    if (entity == null) {
      entity = new SessionEntity();
      entity.setSessionId(session.id());
      entity.setProfileName(session.profileName());
      entity.setChannel(orEmpty(session.channel()));
      entity.setUserId(orEmpty(session.userId()));
      entity.setCreatedAt(session.createdAt());
    }
    entity.setMessagesJson(writeMessages(session.messages()));
    entity.setStatus(session.status());
    entity.setLastActiveAt(SessionCursorCodec.normalizeToMillis(session.lastActiveAt()));
    if (session.ownerPrincipalId() != null && !session.ownerPrincipalId().isBlank()) {
      entity.setOwnerPrincipalId(session.ownerPrincipalId());
      entity.setVisibility(session.visibility().dbValue());
    } else if (entity.getVisibility() == null || entity.getVisibility().isBlank()) {
      entity.setVisibility(session.visibility().dbValue());
    }
    entity.setHistoryVersion(entity.getHistoryVersion() + 1);
    repository.save(entity);
    session.updateHistoryVersion(entity.getHistoryVersion());
  }

  private static boolean blank(String value) {
    return value == null || value.isBlank();
  }

  private static String orEmpty(String value) {
    return value == null ? "" : value;
  }

  private Session restore(SessionEntity entity) {
    return Session.rehydrate(
        entity.getSessionId(),
        entity.getProfileName(),
        entity.getChannel(),
        entity.getUserId(),
        entity.getStatus(),
        entity.getCreatedAt(),
        entity.getLastActiveAt(),
        readMessages(entity.getMessagesJson()),
        entity.getOwnerPrincipalId(),
        SessionVisibility.fromDb(entity.getVisibility()),
        entity.getHistoryVersion());
  }

  private String writeMessages(List<SessionMessage> messages) {
    try {
      return mapper.writeValueAsString(messages == null ? List.of() : messages);
    } catch (JsonProcessingException e) {
      // 历史写不进去等于会话丢失，必须显式失败而不是静默存空。
      throw new IllegalStateException("对话历史序列化失败: " + e.getOriginalMessage(), e);
    }
  }

  /** 测试专用：按与运行期一致的 mapper 反序列化一段旧 JSON，用于 020 旧会话兼容验收。 */
  static Session parseMessagesForTest(
      String messagesJson, String sessionId, String profileName, String channel) {
    List<SessionMessage> messages;
    try {
      messages =
          new ObjectMapper()
              .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
              .readValue(messagesJson, new TypeReference<List<SessionMessage>>() {});
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("对话历史反序列化失败: " + e.getOriginalMessage(), e);
    }
    return Session.rehydrate(
        sessionId, profileName, channel, "alice", "active", Instant.now(), Instant.now(), messages);
  }

  private List<SessionMessage> readMessages(String messagesJson) {
    if (messagesJson == null || messagesJson.isBlank()) {
      return List.of();
    }
    try {
      return mapper.readValue(messagesJson, new TypeReference<List<SessionMessage>>() {});
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("对话历史反序列化失败: " + e.getOriginalMessage(), e);
    }
  }
}
