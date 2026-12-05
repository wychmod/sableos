package com.sableos.core.filechange;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;

/**
 * {@link FileVersionTracker} 的默认实现（025）：按会话分桶、容量有界、并发安全。
 *
 * <p>桶内用 {@code ReentrantLock} + {@code LinkedHashMap}（访问序，淘汰最久未用）。锁内只做内存读写，不含任何阻塞 I/O ——JDK 21
 * 虚拟线程下 {@code synchronized} 包 I/O 会钉住载体线程（AGENTS.md §5.2）。
 */
public final class DefaultFileVersionTracker implements FileVersionTracker {

  /** 会话桶总数上限：会话维度同样必须有界，否则长期运行的进程会按 session 无界增长（单桶有界只挡住单个会话）。 超限时按访问序淘汰最久未用的会话桶。 */
  private static final int DEFAULT_MAX_SESSIONS = 512;

  private final int maxPerSession;
  private final Clock clock;
  private final ReentrantLock sessionsLock = new ReentrantLock();
  private final Map<String, SessionBucket> buckets;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：clock 是注入的协作者，本类不暴露它、也不返回其内部集合。" + "撤销条件：新增暴露该字段的 getter。")
  public DefaultFileVersionTracker(int maxPerSession, Clock clock) {
    this(maxPerSession, DEFAULT_MAX_SESSIONS, clock);
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：clock 是注入的协作者，本类不暴露它、也不返回其内部集合。" + "撤销条件：新增暴露该字段的 getter。")
  public DefaultFileVersionTracker(int maxPerSession, int maxSessions, Clock clock) {
    this.maxPerSession = maxPerSession <= 0 ? 1024 : maxPerSession;
    this.buckets = new BoundedSessionMap(maxSessions <= 0 ? DEFAULT_MAX_SESSIONS : maxSessions);
    this.clock = clock == null ? Clock.systemUTC() : clock;
  }

  @Override
  public void record(String sessionId, String runId, FileVersion version) {
    if (sessionId == null || sessionId.isBlank() || version == null) {
      return;
    }
    SessionBucket bucket;
    sessionsLock.lock();
    try {
      bucket = buckets.computeIfAbsent(sessionId, key -> new SessionBucket(maxPerSession));
    } finally {
      sessionsLock.unlock();
    }
    bucket.put(
        FilePaths.normalize(Path.of(version.resolvedRealPath())),
        new TrackedFileVersion(sessionId, runId, version, Instant.now(clock)));
  }

  @Override
  public Optional<TrackedFileVersion> find(String sessionId, Path resolvedRealPath) {
    if (sessionId == null || sessionId.isBlank() || resolvedRealPath == null) {
      return Optional.empty();
    }
    SessionBucket bucket;
    sessionsLock.lock();
    try {
      bucket = buckets.get(sessionId);
    } finally {
      sessionsLock.unlock();
    }
    if (bucket == null) {
      return Optional.empty();
    }
    return bucket.get(FilePaths.normalize(resolvedRealPath));
  }

  @Override
  public void clearSession(String sessionId) {
    if (sessionId == null) {
      return;
    }
    sessionsLock.lock();
    try {
      buckets.remove(sessionId);
    } finally {
      sessionsLock.unlock();
    }
  }

  /** 按访问顺序淘汰的会话桶表（静态嵌套类，避免匿名子类被 SpotBugs 判为可静态化）。 */
  private static final class BoundedSessionMap extends LinkedHashMap<String, SessionBucket> {

    private static final long serialVersionUID = 1L;

    private final int maxSessions;

    private BoundedSessionMap(int maxSessions) {
      super(16, 0.75f, true);
      this.maxSessions = maxSessions;
    }

    @Override
    protected boolean removeEldestEntry(Map.Entry<String, SessionBucket> eldest) {
      return size() > maxSessions;
    }
  }

  /** 单会话的版本桶：LRU 淘汰 + 显式锁。 */
  private static final class SessionBucket {

    private final ReentrantLock lock = new ReentrantLock();
    private final Map<String, TrackedFileVersion> entries;

    private SessionBucket(int maxEntries) {
      this.entries = new BoundedVersionMap(maxEntries);
    }

    private void put(String key, TrackedFileVersion value) {
      lock.lock();
      try {
        entries.put(key, value);
      } finally {
        lock.unlock();
      }
    }

    private Optional<TrackedFileVersion> get(String key) {
      lock.lock();
      try {
        return Optional.ofNullable(entries.get(key));
      } finally {
        lock.unlock();
      }
    }
  }

  /** 按访问顺序淘汰的版本表（静态嵌套类，避免匿名子类被 SpotBugs 判为可静态化）。 */
  private static final class BoundedVersionMap extends LinkedHashMap<String, TrackedFileVersion> {

    private static final long serialVersionUID = 1L;

    private final int maxEntries;

    private BoundedVersionMap(int maxEntries) {
      super(16, 0.75f, true);
      this.maxEntries = maxEntries;
    }

    @Override
    protected boolean removeEldestEntry(Map.Entry<String, TrackedFileVersion> eldest) {
      return size() > maxEntries;
    }
  }
}
