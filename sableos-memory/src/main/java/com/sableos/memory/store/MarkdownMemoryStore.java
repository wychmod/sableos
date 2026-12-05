package com.sableos.memory.store;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.agent.ToolExecutionContext;
import com.sableos.core.memory.MemoryCategory;
import com.sableos.core.memory.MemoryEntryRecord;
import com.sableos.core.memory.MemoryFactMetadata;
import com.sableos.core.memory.MemoryReconciliationProbe;
import com.sableos.memory.LongTermMemoryStore;
import com.sableos.memory.MemoryScope;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 默认长期记忆后端：按 Profile 分目录的 {@code MEMORY.md}，按 "## 核心记忆" / "## 归档记忆" 分区。
 *
 * <p>第 30 节起，有 Agent 执行上下文时记忆落到 {@code agents/<name>/MEMORY.md}（这个 Agent 自己的成长记录，跟它的 {@code
 * AGENT.md} / {@code skills/} 同目录）；无上下文时回退按 Profile 分目录的全局路径，保持既有行为。
 *
 * <p>每次重新读文件（契约一）；截断只裁归档区字符串（契约二）；recall 只搜归档区（契约四）。
 *
 * <p><b>027 元信息</b>：每行末尾可选单行紧凑 JSON 注释 {@code <!-- sableos:mem {...} -->}，承载条目 ID、关联键、分类、来源 运行 /
 * 会话、有效期、确认与作废审计。既有无标签行按「无过期、未作废、无关联」解析，条目 ID 由位置 / 内容哈希稳定派生，因此旧文件 100% 兼容。渲染进提示词前一律剥离该注释。
 *
 * <p><b>并发与原子性</b>：按目标文件路径哈希的条纹 {@link ReentrantLock} 保护读改写，写临时文件后原子替换，
 * 避免「两个虚拟线程各读一份、后写覆盖前写」；持锁期间只做本地文件 IO，没有 {@code synchronized}。
 */
public class MarkdownMemoryStore implements LongTermMemoryStore {

  private static final String CORE_HEADER = "## 核心记忆";
  private static final String ARCHIVE_HEADER = "## 归档记忆";
  private static final int MAX_ARCHIVE_CHARS = 4000;

  /** Agent 名必须是安全目录段；「../」「a/b」等一律回退全局路径。 */
  private static final Pattern SAFE_AGENT = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}");

  /** 行首 {@code - [2026-10-10] } 日期前缀。 */
  private static final Pattern LINE_PREFIX =
      Pattern.compile("^- \\[([0-9]{4}-[0-9]{2}-[0-9]{2})\\] ");

  private static final String META_OPEN = "<!-- sableos:mem ";
  private static final String META_CLOSE = " -->";
  private static final String LINE_PREFIX_FORMAT = "- [%s] ";
  private static final String EXPIRED_MARK_FORMAT = "[已过期·待复核 expiredAt=%s] ";
  private static final String EXPIRED_CORE_NOTICE =
      "以下标注 [已过期·待复核] 的核心记忆已超过有效期，仅供核对参考，请勿作为当前有效事实直接执行，待授权用户更新或作废。";
  private static final String LEGACY_ID_PREFIX = "md_";
  private static final int LEGACY_ID_LENGTH = 16;
  private static final int LOCK_STRIPES = 64;
  private static final String TEMP_SUFFIX = ".tmp";
  private static final String TEMP_FILE_PREFIX = "memory-md-";
  private static final ObjectMapper MAPPER =
      new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

  private final Path workspaceRoot;
  private final Clock clock;
  private final ReentrantLock[] stripes = new ReentrantLock[LOCK_STRIPES];

  public MarkdownMemoryStore(Path workspaceRoot) {
    this(workspaceRoot, Clock.systemUTC());
  }

  public MarkdownMemoryStore(Path workspaceRoot, Clock clock) {
    this.workspaceRoot = Objects.requireNonNull(workspaceRoot, "workspaceRoot 不能为空");
    this.clock = clock == null ? Clock.systemUTC() : clock;
    for (int i = 0; i < LOCK_STRIPES; i++) {
      stripes[i] = new ReentrantLock();
    }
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

    Path file = memoryFile(profileName);
    ReentrantLock lock = lockFor(file);
    lock.lock();
    try {
      ensureFile(file);
      Document doc = readDocument(file);
      Entry entry =
          new Entry(
              LocalDate.now(),
              normalizeContent(content),
              metadata == null ? MemoryFactMetadata.empty() : metadata,
              null);
      if (scope == MemoryScope.CORE) {
        doc.core.add(entry);
      } else {
        doc.archive.add(entry);
      }
      writeDocument(file, doc);
      return entry.entryId(profileName, scope);
    } finally {
      lock.unlock();
    }
  }

  @Override
  public String load(String profileName) {
    Objects.requireNonNull(profileName, "profileName 不能为空");

    Path file = memoryFile(profileName);
    ReentrantLock lock = lockFor(file);
    lock.lock();
    try {
      if (!Files.exists(file)) {
        return "";
      }
      Document doc = readDocument(file);
      Instant now = clock.instant();
      String core = renderCore(doc.core, profileName, now);
      String archive = truncateIfNeeded(renderArchive(doc.archive, profileName, now));
      return (core + "\n" + archive).strip();
    } finally {
      lock.unlock();
    }
  }

  @Override
  public List<String> recallByKeyword(String keyword, String profileName) {
    Objects.requireNonNull(keyword, "keyword 不能为空");
    Objects.requireNonNull(profileName, "profileName 不能为空");

    Path file = memoryFile(profileName);
    ReentrantLock lock = lockFor(file);
    lock.lock();
    try {
      if (!Files.exists(file)) {
        return List.of();
      }
      Document doc = readDocument(file);
      Instant now = clock.instant();
      List<String> hits = new ArrayList<>();
      for (Entry entry : doc.archive) {
        if (entry.isSuppressed(now)) {
          continue;
        }
        String line = entry.renderLine(profileName, MemoryScope.ARCHIVAL);
        if (line.contains(keyword)) {
          hits.add(line);
        }
      }
      return List.copyOf(hits);
    } finally {
      lock.unlock();
    }
  }

  @Override
  public List<MemoryEntryRecord> loadEntries(String profileName, boolean includeInvalidated) {
    Objects.requireNonNull(profileName, "profileName 不能为空");
    Path file = memoryFile(profileName);
    ReentrantLock lock = lockFor(file);
    lock.lock();
    try {
      if (!Files.exists(file)) {
        return List.of();
      }
      Document doc = readDocument(file);
      List<MemoryEntryRecord> records = new ArrayList<>(doc.core.size() + doc.archive.size());
      appendRecords(records, doc.core, profileName, MemoryScope.CORE, includeInvalidated);
      appendRecords(records, doc.archive, profileName, MemoryScope.ARCHIVAL, includeInvalidated);
      return List.copyOf(records);
    } finally {
      lock.unlock();
    }
  }

  @Override
  public MemoryReconciliationProbe.ProbeResult probeByCorrelationId(
      String profileName, MemoryScope scope, String correlationId) {
    if (correlationId == null || correlationId.isBlank()) {
      return MemoryReconciliationProbe.ProbeResult.indeterminate("缺少关联键");
    }
    Path file = memoryFile(profileName);
    ReentrantLock lock = lockFor(file);
    lock.lock();
    try {
      if (!Files.exists(file)) {
        return MemoryReconciliationProbe.ProbeResult.notFound();
      }
      Document doc = readDocument(file);
      List<Entry> section = scope == MemoryScope.CORE ? doc.core : doc.archive;
      for (Entry entry : section) {
        if (correlationId.equals(entry.correlationId())) {
          return MemoryReconciliationProbe.ProbeResult.found(entry.entryId(profileName, scope));
        }
      }
      return MemoryReconciliationProbe.ProbeResult.notFound();
    } catch (UncheckedIOException readFailure) {
      return MemoryReconciliationProbe.ProbeResult.indeterminate("读取 MEMORY.md 失败");
    } finally {
      lock.unlock();
    }
  }

  @Override
  public boolean invalidateEntry(
      String profileName, String entryId, String operatorId, Instant invalidatedAt) {
    if (entryId == null || entryId.isBlank()) {
      return false;
    }
    Path file = memoryFile(profileName);
    ReentrantLock lock = lockFor(file);
    lock.lock();
    try {
      if (!Files.exists(file)) {
        return false;
      }
      Document doc = readDocument(file);
      Instant when = invalidatedAt == null ? clock.instant() : invalidatedAt;
      boolean coreHit =
          invalidateIn(doc.core, profileName, MemoryScope.CORE, entryId, operatorId, when);
      if (coreHit) {
        writeDocument(file, doc);
        return true;
      }
      boolean archiveHit =
          invalidateIn(doc.archive, profileName, MemoryScope.ARCHIVAL, entryId, operatorId, when);
      if (archiveHit) {
        writeDocument(file, doc);
        return true;
      }
      return false;
    } finally {
      lock.unlock();
    }
  }

  private static boolean invalidateIn(
      List<Entry> entries,
      String profileName,
      MemoryScope scope,
      String entryId,
      String operatorId,
      Instant when) {
    for (int i = 0; i < entries.size(); i++) {
      Entry entry = entries.get(i);
      if (entryId.equals(entry.entryId(profileName, scope))) {
        entries.set(i, entry.invalidated(operatorId, when));
        return true;
      }
    }
    return false;
  }

  private static void appendRecords(
      List<MemoryEntryRecord> target,
      List<Entry> entries,
      String profileName,
      MemoryScope scope,
      boolean includeInvalidated) {
    for (Entry entry : entries) {
      if (!includeInvalidated && entry.metadata().isInvalidated()) {
        continue;
      }
      target.add(
          new MemoryEntryRecord(
              entry.entryId(profileName, scope),
              profileName,
              scope.toFactScope(),
              entry.content(),
              entry.createdAt(),
              entry.metadata(),
              null));
    }
  }

  /** 核心区：永不截断；已作废条目不再注入；已过期条目保留原文并显式标注失效。 */
  private static String renderCore(List<Entry> entries, String profileName, Instant now) {
    List<String> rendered = new ArrayList<>(entries.size());
    boolean anyExpired = false;
    for (Entry entry : entries) {
      if (entry.metadata().isInvalidated()) {
        continue;
      }
      if (entry.isExpired(now)) {
        anyExpired = true;
        rendered.add(
            String.format(EXPIRED_MARK_FORMAT, entry.metadata().expiresAt()) + entry.content());
      } else {
        rendered.add(entry.content());
      }
    }
    if (anyExpired) {
      rendered.add(0, EXPIRED_CORE_NOTICE);
    }
    return String.join("\n", rendered);
  }

  /** 归档区：已作废或已过期的条目一律不注入当前任务。 */
  private static String renderArchive(List<Entry> entries, String profileName, Instant now) {
    List<String> rendered = new ArrayList<>(entries.size());
    for (Entry entry : entries) {
      if (entry.isSuppressed(now)) {
        continue;
      }
      rendered.add(entry.renderLine(profileName, MemoryScope.ARCHIVAL));
    }
    return String.join("\n", rendered);
  }

  /**
   * 该读写哪个 {@code MEMORY.md}（第 30 节）：有合法 Agent 上下文 → 该 Agent 目录下的专属记忆； 否则回退到按 Profile 分目录的全局路径（非
   * Agent 触发的直接调用、单测，行为与改动前一致）。
   *
   * <p>Agent 名做安全校验：非法段一律回退全局，防止目录穿越。
   */
  private Path memoryFile(String profileName) {
    String agent = ToolExecutionContext.agentName();
    if (agent != null && SAFE_AGENT.matcher(agent).matches()) {
      return workspaceRoot.resolve("agents").resolve(agent).resolve("MEMORY.md");
    }
    return workspaceRoot.resolve("memory").resolve(profileName).resolve("MEMORY.md");
  }

  private ReentrantLock lockFor(Path file) {
    return stripes[Math.floorMod(file.toAbsolutePath().normalize().hashCode(), LOCK_STRIPES)];
  }

  private void ensureFile(Path file) {
    Path parent = file.getParent();
    if (parent == null) {
      throw new IllegalArgumentException("MEMORY.md 路径必须有父目录: " + file);
    }
    try {
      Files.createDirectories(parent);
      if (!Files.exists(file)) {
        Files.writeString(
            file, CORE_HEADER + "\n\n" + ARCHIVE_HEADER + "\n", StandardCharsets.UTF_8);
      }
    } catch (IOException e) {
      throw new UncheckedIOException("无法初始化 MEMORY.md: " + file, e);
    }
  }

  private Document readDocument(Path file) {
    String raw = readString(file);
    Document doc = new Document();
    int coreStart = raw.indexOf(CORE_HEADER);
    int archiveStart = raw.indexOf(ARCHIVE_HEADER);
    if (coreStart >= 0 && archiveStart >= 0) {
      if (coreStart < archiveStart) {
        doc.core.addAll(
            parseEntries(raw.substring(coreStart + CORE_HEADER.length(), archiveStart)));
        doc.archive.addAll(parseEntries(raw.substring(archiveStart + ARCHIVE_HEADER.length())));
      } else {
        doc.archive.addAll(
            parseEntries(raw.substring(archiveStart + ARCHIVE_HEADER.length(), coreStart)));
        doc.core.addAll(parseEntries(raw.substring(coreStart + CORE_HEADER.length())));
      }
    } else if (coreStart >= 0) {
      doc.core.addAll(parseEntries(raw.substring(coreStart + CORE_HEADER.length())));
    } else if (archiveStart >= 0) {
      doc.archive.addAll(parseEntries(raw.substring(archiveStart + ARCHIVE_HEADER.length())));
    }
    return doc;
  }

  private static List<Entry> parseEntries(String section) {
    List<Entry> entries = new ArrayList<>();
    for (String line : section.lines().toList()) {
      String trimmed = line.strip();
      if (!trimmed.isEmpty()) {
        entries.add(Entry.parse(trimmed));
      }
    }
    return entries;
  }

  private void writeDocument(Path file, Document doc) {
    StringBuilder sb = new StringBuilder();
    sb.append(CORE_HEADER).append("\n");
    for (Entry entry : doc.core) {
      sb.append(entry.toRawLine()).append("\n");
    }
    sb.append(ARCHIVE_HEADER).append("\n");
    for (Entry entry : doc.archive) {
      sb.append(entry.toRawLine()).append("\n");
    }
    writeAtomically(file, sb.toString());
  }

  /**
   * 写临时文件后原子替换，避免读到半截文件。
   *
   * <p><b>为什么用固定前缀而不取 {@code file.getFileName()}</b>：根路径上 {@code getFileName()} 返回 {@code
   * null}（SpotBugs {@code
   * NP_NULL_ON_SOME_PATH_FROM_RETURN_VALUE}）；固定前缀既更短也更稳定。临时文件与目标同目录，才具备原子替换的前提。
   *
   * <p>PATH_TRAVERSAL_IN：目标目录由 {@code workspaceRoot} + 已校验的 Agent 名（{@code SAFE_AGENT}）派生，或 {@code
   * profileName} 显式指定；本方法只在该目录内建临时文件，不读取外部路径内容。
   */
  @SuppressFBWarnings(
      value = "PATH_TRAVERSAL_IN",
      justification =
          "确认误报：临时文件建在 MEMORY.md 所在目录内（由 workspaceRoot + 已校验 Agent 名派生），"
              + "只写入本类生成的内容，不读取该路径上的既有文件。撤销条件：改为从外部路径读取内容或允许未校验目录段。")
  private static void writeAtomically(Path file, String content) {
    Path parent = file.getParent();
    if (parent == null) {
      throw new IllegalArgumentException("MEMORY.md 路径必须有父目录: " + file);
    }
    try {
      Files.createDirectories(parent);
      Path temp = Files.createTempFile(parent, TEMP_FILE_PREFIX, TEMP_SUFFIX);
      Files.writeString(temp, content, StandardCharsets.UTF_8);
      try {
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      } catch (AtomicMoveNotSupportedException notAtomic) {
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
      }
    } catch (IOException e) {
      throw new UncheckedIOException("无法写入 MEMORY.md: " + file, e);
    }
  }

  private String truncateIfNeeded(String archive) {
    if (archive.length() <= MAX_ARCHIVE_CHARS) {
      return archive;
    }
    return archive.substring(archive.length() - MAX_ARCHIVE_CHARS);
  }

  private String readString(Path file) {
    try {
      return Files.readString(file, StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException("无法读取 MEMORY.md: " + file, e);
    }
  }

  /**
   * 正文入库前归一化为单行，并转义 HTML 注释边界（{@code <!--} / {@code -->}）。
   *
   * <p>不转义时，正文里出现的 {@code -->} 会让行尾元信息注释提前闭合，下次解析就读到被截断的内容； 换行会破坏「一行一条」的结构。
   */
  private static String normalizeContent(String content) {
    String singleLine = content.replaceAll("[\\r\\n]+", " ").strip();
    return singleLine.replace("<!--", "&#60;!--").replace("-->", "--&#62;");
  }

  /** 单行条目：日期 + 正文 + 可选元信息。 */
  private record Entry(
      LocalDate date, String content, MemoryFactMetadata metadata, String explicitId) {

    static Entry parse(String rawLine) {
      String body = rawLine;
      LocalDate date = LocalDate.now();
      Matcher prefix = LINE_PREFIX.matcher(rawLine);
      if (prefix.find()) {
        try {
          date = LocalDate.parse(prefix.group(1));
        } catch (RuntimeException malformedDate) {
          date = LocalDate.now();
        }
        body = rawLine.substring(prefix.end());
      }
      int metaStart = body.lastIndexOf(META_OPEN);
      String content = body;
      MetaJson meta = null;
      if (metaStart >= 0 && body.endsWith(META_CLOSE)) {
        String json =
            body.substring(metaStart + META_OPEN.length(), body.length() - META_CLOSE.length());
        meta = parseMeta(json);
        // 只有元信息真能解析时才剥离注释：JSON 非法时保留整行，避免静默吞掉用户正文。
        if (meta != null) {
          content = body.substring(0, metaStart).strip();
        }
      }
      return new Entry(date, content, toMetadata(meta), meta == null ? null : meta.id());
    }

    private static MetaJson parseMeta(String json) {
      try {
        return MAPPER.readValue(json, MetaJson.class);
      } catch (IOException malformed) {
        return null;
      }
    }

    private static MemoryFactMetadata toMetadata(MetaJson meta) {
      if (meta == null) {
        return MemoryFactMetadata.empty();
      }
      return new MemoryFactMetadata(
          meta.candidate(),
          meta.cid(),
          meta.run(),
          meta.sess(),
          parseCategory(meta.cat()),
          parseInstant(meta.exp()),
          meta.by(),
          parseInstant(meta.at()),
          parseInstant(meta.inv()),
          meta.invBy());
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

    private static Instant parseInstant(String value) {
      if (value == null || value.isBlank()) {
        return null;
      }
      try {
        return Instant.parse(value);
      } catch (RuntimeException malformed) {
        return null;
      }
    }

    /** 稳定条目 ID：显式注释优先，否则按 Profile + 分区 + 原文哈希派生（旧行兼容）。 */
    String entryId(String profileName, MemoryScope scope) {
      if (explicitId != null && !explicitId.isBlank()) {
        return explicitId;
      }
      String digest = sha256Hex(profileName + ":" + scope.name() + ":" + content);
      return LEGACY_ID_PREFIX + digest.substring(0, LEGACY_ID_LENGTH);
    }

    Instant createdAt() {
      return date.atStartOfDay(java.time.ZoneOffset.UTC).toInstant();
    }

    boolean isExpired(Instant now) {
      return metadata.isExpiredAt(now);
    }

    /** 归档区：已作废或已过期一律不注入。 */
    boolean isSuppressed(Instant now) {
      return metadata.isInvalidated() || metadata.isExpiredAt(now);
    }

    String correlationId() {
      return metadata.correlationId();
    }

    /** 渲染给提示词 / 检索结果的文本：只保留日期前缀与正文，剥离内部 metadata 注释。 */
    String renderLine(String profileName, MemoryScope scope) {
      return LINE_PREFIX_FORMAT.formatted(date) + content;
    }

    Entry invalidated(String operatorId, Instant when) {
      MemoryFactMetadata base = metadata;
      MemoryFactMetadata next =
          new MemoryFactMetadata(
              base.candidateId(),
              base.correlationId(),
              base.sourceRunId(),
              base.sourceSessionId(),
              base.category(),
              base.expiresAt(),
              base.confirmedBy(),
              base.confirmedAt(),
              when,
              operatorId);
      return new Entry(date, content, next, explicitId);
    }

    /** 落盘用原始行：日期前缀 + 正文 +（有元信息时）单行注释。 */
    String toRawLine() {
      String line = LINE_PREFIX_FORMAT.formatted(date) + content;
      if (hasMetadata()) {
        return line + " " + META_OPEN + toJson() + META_CLOSE;
      }
      return line;
    }

    private boolean hasMetadata() {
      MemoryFactMetadata meta = metadata;
      return meta.correlationId() != null
          || meta.candidateId() != null
          || meta.sourceRunId() != null
          || meta.sourceSessionId() != null
          || meta.category() != null
          || meta.expiresAt() != null
          || meta.confirmedBy() != null
          || meta.confirmedAt() != null
          || meta.invalidatedAt() != null
          || explicitId != null;
    }

    private String toJson() {
      MetaJson json =
          new MetaJson(
              explicitId,
              metadata.candidateId(),
              metadata.correlationId(),
              metadata.category() == null ? null : metadata.category().name(),
              metadata.sourceRunId(),
              metadata.sourceSessionId(),
              iso(metadata.expiresAt()),
              metadata.confirmedBy(),
              iso(metadata.confirmedAt()),
              iso(metadata.invalidatedAt()),
              metadata.invalidatedBy());
      try {
        return MAPPER.writeValueAsString(json);
      } catch (IOException serializationFailure) {
        throw new IllegalStateException("记忆元信息序列化失败", serializationFailure);
      }
    }

    private static String iso(Instant value) {
      return value == null ? null : value.toString();
    }
  }

  /** 元信息 JSON 的紧凑字段名（缩写以缩短 MEMORY.md 行长度）。 */
  record MetaJson(
      String id,
      String candidate,
      String cid,
      String cat,
      String run,
      String sess,
      String exp,
      String by,
      String at,
      String inv,
      String invBy) {}

  private static String sha256Hex(String input) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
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

  private static final class Document {
    final List<Entry> core = new ArrayList<>();
    final List<Entry> archive = new ArrayList<>();
  }
}
