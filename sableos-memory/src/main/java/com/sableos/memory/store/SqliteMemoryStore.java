package com.sableos.memory.store;

import com.sableos.core.memory.MemoryCategory;
import com.sableos.core.memory.MemoryEntryRecord;
import com.sableos.core.memory.MemoryFactMetadata;
import com.sableos.core.memory.MemoryFactScope;
import com.sableos.core.memory.MemoryReconciliationProbe;
import com.sableos.memory.LongTermMemoryStore;
import com.sableos.memory.MemoryScope;
import com.sableos.storage.memory.MemoryEntryEntity;
import com.sableos.storage.memory.MemoryEntryRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * SQLite 长期记忆后端：记忆按条入库，截断变成 {@code LIMIT}，检索变成 {@code LIKE}。
 *
 * <p>每次重新查库（契约一）；核心区用 {@code WHERE scope='CORE'} 全量取（契约二）； {@code recallByKeyword} 只搜归档区（契约四）。
 *
 * <p><b>027 元信息</b>：V15 新增 7 个可空列承载来源 / 分类 / 有效期 / 作废审计 / 关联键。旧行全部为 {@code NULL}，按「无过期、未作废、
 * 无关联」解析，与改动前行为完全一致。核心区已过期事实保留原文并标注失效；归档区已过期 / 已作废一律不注入。
 */
public class SqliteMemoryStore implements LongTermMemoryStore {

  private static final int MAX_ARCHIVE_ROWS = 100;
  private static final String CORE = MemoryScope.CORE.name();
  private static final String ARCHIVAL = MemoryScope.ARCHIVAL.name();
  private static final String EXPIRED_MARK_FORMAT = "[已过期·待复核 expiredAt=%s] ";
  private static final String EXPIRED_CORE_NOTICE =
      "以下标注 [已过期·待复核] 的核心记忆已超过有效期，仅供核对参考，请勿作为当前有效事实直接执行，待授权用户更新或作废。";

  private final MemoryEntryRepository repository;
  private final Clock clock;

  public SqliteMemoryStore(MemoryEntryRepository repository) {
    this(repository, Clock.systemUTC());
  }

  public SqliteMemoryStore(MemoryEntryRepository repository, Clock clock) {
    this.repository = Objects.requireNonNull(repository, "repository 不能为空");
    this.clock = clock == null ? Clock.systemUTC() : clock;
  }

  @Override
  public void append(String content, MemoryScope scope, String profileName) {
    appendWithMetadata(content, scope, profileName, MemoryFactMetadata.empty());
  }

  @Override
  public String appendWithMetadata(
      String content, MemoryScope scope, String profileName, MemoryFactMetadata metadata) {
    Objects.requireNonNull(content, "content 不能为空");
    Objects.requireNonNull(scope, "scope 不能为空");
    Objects.requireNonNull(profileName, "profileName 不能为空");

    MemoryEntryEntity entity =
        new MemoryEntryEntity(profileName, scope.name(), content, clock.instant());
    if (metadata != null) {
      entity.setSourceRunId(metadata.sourceRunId());
      entity.setSourceSessionId(metadata.sourceSessionId());
      entity.setCategory(metadata.category() == null ? null : metadata.category().name());
      entity.setExpiresAt(metadata.expiresAt());
      entity.setInvalidatedAt(metadata.invalidatedAt());
      entity.setInvalidatedBy(metadata.invalidatedBy());
      entity.setCorrelationId(metadata.correlationId());
    }
    return String.valueOf(repository.save(entity).getId());
  }

  @Override
  public String load(String profileName) {
    Objects.requireNonNull(profileName, "profileName 不能为空");

    Instant now = clock.instant();
    String core = renderCore(repository.findCoreByProfile(profileName), now);
    String archive =
        renderArchive(repository.findRecentArchivalByProfile(profileName, MAX_ARCHIVE_ROWS), now);
    return (core + "\n" + archive).strip();
  }

  @Override
  public List<String> recallByKeyword(String keyword, String profileName) {
    Objects.requireNonNull(keyword, "keyword 不能为空");
    Objects.requireNonNull(profileName, "profileName 不能为空");

    Instant now = clock.instant();
    return repository.searchArchivalByProfile(profileName, "%" + escapeLike(keyword) + "%").stream()
        .filter(entity -> isEffective(entity, ARCHIVAL, now))
        .map(MemoryEntryEntity::getContent)
        .collect(Collectors.toList());
  }

  @Override
  public List<MemoryEntryRecord> loadEntries(String profileName, boolean includeInvalidated) {
    Objects.requireNonNull(profileName, "profileName 不能为空");
    List<MemoryEntryRecord> records = new ArrayList<>();
    for (MemoryEntryEntity entity : repository.findAllByProfile(profileName)) {
      if (!includeInvalidated && entity.getInvalidatedAt() != null) {
        continue;
      }
      records.add(toRecord(entity));
    }
    return List.copyOf(records);
  }

  @Override
  public MemoryReconciliationProbe.ProbeResult probeByCorrelationId(
      String profileName, MemoryScope scope, String correlationId) {
    if (correlationId == null || correlationId.isBlank()) {
      return MemoryReconciliationProbe.ProbeResult.indeterminate("缺少关联键");
    }
    try {
      return repository
          .findByCorrelation(profileName, scope.name(), correlationId)
          .map(
              entity -> MemoryReconciliationProbe.ProbeResult.found(String.valueOf(entity.getId())))
          .orElseGet(MemoryReconciliationProbe.ProbeResult::notFound);
    } catch (RuntimeException databaseFailure) {
      return MemoryReconciliationProbe.ProbeResult.indeterminate("查询 memory_entries 失败");
    }
  }

  @Override
  public boolean invalidateEntry(
      String profileName, String entryId, String operatorId, Instant invalidatedAt) {
    Long id = parseId(entryId);
    if (id == null) {
      return false;
    }
    Instant when = invalidatedAt == null ? clock.instant() : invalidatedAt;
    return repository.invalidateByIdAndProfile(id, profileName, operatorId, when) > 0;
  }

  private static Long parseId(String entryId) {
    if (entryId == null || entryId.isBlank()) {
      return null;
    }
    try {
      return Long.valueOf(entryId.trim());
    } catch (NumberFormatException notNumeric) {
      return null;
    }
  }

  private static MemoryEntryRecord toRecord(MemoryEntryEntity entity) {
    MemoryFactScope scope =
        CORE.equals(entity.getScope()) ? MemoryFactScope.CORE : MemoryFactScope.ARCHIVAL;
    MemoryFactMetadata metadata =
        (entity.getCorrelationId() == null
                && entity.getSourceRunId() == null
                && entity.getSourceSessionId() == null
                && entity.getCategory() == null
                && entity.getExpiresAt() == null
                && entity.getInvalidatedAt() == null)
            ? MemoryFactMetadata.empty()
            : new MemoryFactMetadata(
                null,
                entity.getCorrelationId(),
                entity.getSourceRunId(),
                entity.getSourceSessionId(),
                parseCategory(entity.getCategory()),
                entity.getExpiresAt(),
                null,
                null,
                entity.getInvalidatedAt(),
                entity.getInvalidatedBy());
    return new MemoryEntryRecord(
        String.valueOf(entity.getId()),
        entity.getProfileName(),
        scope,
        entity.getContent(),
        entity.getCreatedAt(),
        metadata,
        null);
  }

  private static MemoryCategory parseCategory(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    try {
      return MemoryCategory.valueOf(value);
    } catch (IllegalArgumentException unknown) {
      return null;
    }
  }

  /** 核心区：永不截断；已作废条目不再注入；已过期条目保留原文并显式标注失效。 */
  private static String renderCore(List<MemoryEntryEntity> entries, Instant now) {
    List<String> rendered = new ArrayList<>(entries.size());
    boolean anyExpired = false;
    for (MemoryEntryEntity entity : entries) {
      if (entity.getInvalidatedAt() != null) {
        continue;
      }
      String line = "- [" + entity.getCreatedAt() + "] " + entity.getContent();
      if (isExpired(entity, now)) {
        anyExpired = true;
        rendered.add(
            String.format(EXPIRED_MARK_FORMAT, entity.getExpiresAt()) + entity.getContent());
      } else {
        rendered.add(line);
      }
    }
    if (anyExpired) {
      rendered.add(0, EXPIRED_CORE_NOTICE);
    }
    return String.join("\n", rendered);
  }

  /** 归档区：已作废或已过期的条目一律不注入当前任务。 */
  private static String renderArchive(List<MemoryEntryEntity> entries, Instant now) {
    List<String> rendered = new ArrayList<>(entries.size());
    for (MemoryEntryEntity entity : entries) {
      if (!isEffective(entity, ARCHIVAL, now)) {
        continue;
      }
      rendered.add("- [" + entity.getCreatedAt() + "] " + entity.getContent());
    }
    return String.join("\n", rendered);
  }

  private static boolean isExpired(MemoryEntryEntity entity, Instant now) {
    return entity.getExpiresAt() != null && !entity.getExpiresAt().isAfter(now);
  }

  /** 归档区有效性：未作废且未过期。 */
  private static boolean isEffective(MemoryEntryEntity entity, String scope, Instant now) {
    if (entity.getInvalidatedAt() != null) {
      return false;
    }
    return !(ARCHIVAL.equals(scope) && isExpired(entity, now));
  }

  /**
   * 转义 SQL {@code LIKE} 的通配符，使其按字面量匹配。
   *
   * <p>不转义时用户搜 {@code %} 会命中全部归档、搜 {@code _} 会匹配任意单字符（通配符逃逸）。 转义符选用 {@code !} 而非反斜杠：SQLite 的 {@code
   * ESCAPE} 子句要求单字符，而 Java 字符串里的 {@code "\\"} 在两个解析层（Java 字面量 → SQL 文本）各缩一次，极易写成一个空字符或两个字符，导致运行时报
   * {@code ESCAPE expression must be a single character}。{@code !} 无转义歧义，且不是 LIKE 元字符。
   *
   * <p>转义符自身必须先被转义，因此 {@code !} 要放在替换链最前。
   */
  private static String escapeLike(String keyword) {
    return keyword.replace("!", "!!").replace("%", "!%").replace("_", "!_");
  }
}
