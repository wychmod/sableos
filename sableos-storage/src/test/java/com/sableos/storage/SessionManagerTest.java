package com.sableos.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.core.session.SessionManager.OpenIntent;
import com.sableos.core.session.SessionMessage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 会话管理器验收（课件 harness）：同一三元组幂等、任一维度不同即隔离、session_id 只按 {@code channel:user:profile} 一处拼接。
 *
 * <p>真 Flyway + 临时 SQLite（本地默认档），零网络。方法名英文，课件中文原文进 {@link DisplayName}。
 */
@SpringBootTest(classes = StorageTestApplication.class)
class SessionManagerTest {

  private static final String DB_URL = "jdbc:sqlite:" + tempDbPath();

  @DynamicPropertySource
  static void overrideDatasource(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> DB_URL);
    registry.add(
        "spring.jpa.database-platform", () -> "org.hibernate.community.dialect.SQLiteDialect");
    registry.add("spring.flyway.locations", () -> "classpath:db/migration/{vendor}");
    registry.add("spring.datasource.hikari.data-source-properties.journal_mode", () -> "WAL");
    registry.add("spring.datasource.hikari.data-source-properties.busy_timeout", () -> "5000");
    registry.add(
        "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type", () -> "TIMESTAMP");
  }

  private static String tempDbPath() {
    try {
      Path path = Files.createTempFile("sableos-session-manager-", ".db");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Autowired private SessionManager sessionManager;
  @Autowired private SessionRepository repository;

  @BeforeEach
  void cleanTable() {
    repository.deleteAll();
  }

  @Test
  @DisplayName("同一三元组_历次getOrCreate都是同一个Session")
  void getOrCreate_sameTriple_returnsSameSession() {
    Session first = sessionManager.getOrCreate("cli", "wang", "default");
    Session second = sessionManager.getOrCreate("cli", "wang", "default");

    // 幂等：多轮对话靠它串起来
    assertThat(first.id()).isEqualTo(second.id());
    assertThat(second.messages()).isEmpty();
    assertThat(sessionManager.get(first.id())).isPresent();
  }

  @Test
  @DisplayName("并发首次建会话_同键收敛且不同键都能保存")
  void getOrCreate_concurrentFirstWrites_convergeAndPersist() throws Exception {
    int callers = 8;
    CountDownLatch ready = new CountDownLatch(callers);
    CountDownLatch start = new CountDownLatch(1);
    List<Future<Session>> results = new ArrayList<>();
    try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int index = 0; index < callers; index++) {
        String userId = index < 4 ? "shared" : "user-" + index;
        results.add(
            workers.submit(
                () -> {
                  ready.countDown();
                  if (!start.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Concurrent test did not start");
                  }
                  return sessionManager.getOrCreate("web", userId, "demo");
                }));
      }
      assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      Session first = results.getFirst().get(10, TimeUnit.SECONDS);
      for (Future<Session> shared : results.subList(0, 4)) {
        Session same = shared.get(10, TimeUnit.SECONDS);
        assertThat(same.id()).isEqualTo(first.id());
        assertThat(same.createdAt()).isEqualTo(first.createdAt());
      }
      for (int index = 4; index < callers; index++) {
        Session distinct = results.get(index).get(10, TimeUnit.SECONDS);
        assertThat(distinct.userId()).isEqualTo("user-" + index);
      }
    }
    assertThat(repository.count()).isEqualTo(5);
  }

  @Test
  @DisplayName("channel_user_profile任一不同则是不同Session")
  void getOrCreate_anyDimensionDiffers_returnsDifferentSession() {
    Session base = sessionManager.getOrCreate("cli", "wang", "default");

    // channel 不同就是不同会话
    Session otherChannel = sessionManager.getOrCreate("web", "wang", "default");
    assertThat(otherChannel.id()).isNotEqualTo(base.id());

    // user 不同
    Session otherUser = sessionManager.getOrCreate("cli", "li", "default");
    assertThat(otherUser.id()).isNotEqualTo(base.id());

    // profile 不同
    Session otherProfile = sessionManager.getOrCreate("cli", "wang", "weather");
    assertThat(otherProfile.id()).isNotEqualTo(base.id());

    assertThat(repository.count()).isEqualTo(4);
  }

  @Test
  @DisplayName("session_id按channel冒号user冒号profile一处拼接")
  void sessionId_matchesFormula_andIsSoleSource() {
    assertThat(SessionManager.sessionId("cli", "wang", "default")).isEqualTo("cli:wang:default");

    Session session = sessionManager.getOrCreate("scheduler", "scheduler", "digest");
    assertThat(session.id()).isEqualTo("scheduler:scheduler:digest");
    assertThat(session.channel()).isEqualTo("scheduler");
    assertThat(session.status()).isEqualTo("active");
  }

  @Test
  @DisplayName("会话列表_按最后活跃时间倒序且尊重上限")
  void listRecent_ordersByLastActiveDescendingAndLimits() {
    Instant base = Instant.parse("2026-01-01T00:00:00Z");
    repository.save(entity("old", base, base));
    repository.save(entity("newest", base, base.plusSeconds(20)));
    repository.save(entity("middle", base, base.plusSeconds(10)));

    List<Session> recent = sessionManager.listRecent(2);

    assertThat(recent).extracting(Session::id).containsExactly("newest", "middle");
  }

  @Test
  @DisplayName("会话列表_非正数上限返回空列表")
  void listRecent_nonPositiveLimit_returnsEmpty() {
    repository.save(entity("only", Instant.now(), Instant.now()));

    assertThat(sessionManager.listRecent(0)).isEmpty();
    assertThat(sessionManager.listRecent(-1)).isEmpty();
  }

  @Test
  @DisplayName("会话列表_状态过滤在存储侧完成_不被未命中行吃掉名额")
  void listRecent_filtersByStatusBeforeLimiting() {
    Instant base = Instant.parse("2026-01-01T00:00:00Z");
    // 三条更新的 active 排在前面；若先截断再过滤，archived 那条会被挤掉而返回空。
    repository.save(entity("a1", base, base.plusSeconds(30)));
    repository.save(entity("a2", base, base.plusSeconds(20)));
    repository.save(entity("a3", base, base.plusSeconds(10)));
    repository.save(entity("old-archived", "archived", base, base));

    List<Session> archived = sessionManager.listRecent(2, "archived");

    assertThat(archived).extracting(Session::id).containsExactly("old-archived");
    assertThat(sessionManager.listRecent(2, "active"))
        .extracting(Session::id)
        .containsExactly("a1", "a2");
  }

  private static SessionEntity entity(String id, Instant createdAt, Instant lastActiveAt) {
    return entity(id, "active", createdAt, lastActiveAt);
  }

  private static SessionEntity entity(
      String id, String status, Instant createdAt, Instant lastActiveAt) {
    SessionEntity entity = new SessionEntity();
    entity.setSessionId(id);
    entity.setProfileName("default");
    entity.setChannel("cli");
    entity.setUserId("wang");
    entity.setStatus(status);
    entity.setMessagesJson("[]");
    entity.setCreatedAt(createdAt);
    entity.setLastActiveAt(lastActiveAt);
    return entity;
  }

  @Test
  @DisplayName("getOrCreate命中既有行时带回已存历史_新建时为空")
  void getOrCreate_restoresPersistedHistory() {
    Session created = sessionManager.getOrCreate("cli", "wang", "default");
    created.appendUserMessage("你好");
    sessionManager.save(created);

    Session reloaded = sessionManager.getOrCreate("cli", "wang", "default");
    assertThat(reloaded.id()).isEqualTo(created.id());
    assertThat(reloaded.messages()).hasSize(1);
    assertThat(reloaded.messages().get(0).content()).isEqualTo("你好");
  }

  @Test
  @DisplayName("使用面打开活动粘性会话时带回原标识和历史")
  void openUsage_activeSticky_resumesSameHistory() {
    Session created = sessionManager.open("cli", "wang", "default", OpenIntent.USAGE);
    created.appendUserMessage("你好");
    sessionManager.save(created);

    Session resumed = sessionManager.open("cli", "wang", "default", OpenIntent.USAGE);

    assertThat(resumed.id()).isEqualTo("cli:wang:default").isEqualTo(created.id());
    assertThat(resumed.messages()).hasSize(1);
    assertThat(resumed.messages().get(0).content()).isEqualTo("你好");
    assertThat(repository.count()).isEqualTo(1);
  }

  @Test
  @DisplayName("连续两次显式新开得到两条空历史且原会话不变")
  void openNew_twice_createsTwoEmptySessionsAndLeavesOriginal() {
    Session original = sessionManager.getOrCreate("web", "ann", "agent");
    original.appendUserMessage("留着");
    sessionManager.save(original);

    Session first = sessionManager.open("web", "ann", "agent", OpenIntent.NEW);
    Session second = sessionManager.open("web", "ann", "agent", OpenIntent.NEW);

    assertThat(first.id()).isNotEqualTo(original.id()).isNotEqualTo(second.id());
    assertThat(second.id()).isNotEqualTo("web:ann:agent");
    assertThat(first.id()).startsWith("web:ann:agent:");
    assertThat(first.messages()).isEmpty();
    assertThat(second.messages()).isEmpty();
    assertThat(first.status()).isEqualTo("active");
    assertThat(second.status()).isEqualTo("active");
    Session kept = sessionManager.get(original.id()).orElseThrow();
    assertThat(kept.status()).isEqualTo("active");
    assertThat(kept.messages()).hasSize(1);
    assertThat(kept.messages().get(0).content()).isEqualTo("留着");
    assertThat(repository.count()).isEqualTo(3);
  }

  @Test
  @DisplayName("粘性会话归档后使用面默认打开另起一条且不改归档行")
  void openUsage_archivedSticky_opensNewAndKeepsArchivedRow() {
    Session sticky = sessionManager.open("cli", "wang", "split", OpenIntent.USAGE);
    sticky.appendUserMessage("归档前");
    sessionManager.save(sticky);
    assertThat(sessionManager.archive(sticky.id())).isTrue();

    Session first = sessionManager.open("cli", "wang", "split", OpenIntent.USAGE);
    Session second = sessionManager.open("cli", "wang", "split", OpenIntent.USAGE);

    assertThat(first.id()).isNotEqualTo(sticky.id());
    assertThat(second.id()).isNotEqualTo(first.id()).isNotEqualTo(sticky.id());
    assertThat(first.messages()).isEmpty();
    assertThat(second.messages()).isEmpty();
    assertThat(first.status()).isEqualTo("active");
    Session archived = sessionManager.get(sticky.id()).orElseThrow();
    assertThat(archived.status()).isEqualTo("archived");
    assertThat(archived.messages()).hasSize(1);
    assertThat(archived.messages().get(0).content()).isEqualTo("归档前");
  }

  @Test
  @DisplayName("归档后粘性打开和getOrCreate仍写回原标识")
  void stickyOpen_afterArchive_appendsOriginalRow() {
    Session sticky = sessionManager.getOrCreate("scheduler", "scheduler", "digest");
    sticky.appendUserMessage("第一次");
    sessionManager.save(sticky);
    sessionManager.archive(sticky.id());

    Session again = sessionManager.open("scheduler", "scheduler", "digest", OpenIntent.STICKY);
    assertThat(again.id()).isEqualTo("scheduler:scheduler:digest");
    assertThat(again.status()).isEqualTo("archived");
    again.appendUserMessage("归档后追加");
    sessionManager.save(again);

    Session stored = sessionManager.getOrCreate("scheduler", "scheduler", "digest");
    assertThat(stored.id()).isEqualTo(sticky.id());
    assertThat(stored.messages())
        .extracting(SessionMessage::content)
        .containsExactly("第一次", "归档后追加");
    assertThat(repository.count()).isEqualTo(1);
  }

  @Test
  @DisplayName("预先插入的三段式标识在新开之后仍能读能写")
  void preexistingThreePartId_survivesExplicitNew() {
    Instant created = Instant.parse("2024-06-01T00:00:00Z");
    Session probe = sessionManager.getOrCreate("cli", "probe", "probe");
    probe.appendUserMessage("改造前的话");
    sessionManager.save(probe);
    String json = repository.findById(probe.id()).orElseThrow().getMessagesJson();
    repository.deleteAll();

    SessionEntity legacy = entity("cli:wang:default", created, created);
    legacy.setMessagesJson(json);
    repository.save(legacy);

    Session loaded = sessionManager.get("cli:wang:default").orElseThrow();
    assertThat(loaded.messages()).extracting(SessionMessage::content).containsExactly("改造前的话");

    Session spawned = sessionManager.open("cli", "wang", "default", OpenIntent.NEW);
    assertThat(spawned.id()).isNotEqualTo("cli:wang:default");
    assertThat(spawned.messages()).isEmpty();

    loaded.appendUserMessage("仍写在旧行");
    sessionManager.save(loaded);

    assertThat(sessionManager.get("cli:wang:default").orElseThrow().messages())
        .extracting(SessionMessage::content)
        .containsExactly("改造前的话", "仍写在旧行");
    assertThat(sessionManager.get(spawned.id()).orElseThrow().messages()).isEmpty();
  }

  @Test
  @DisplayName("并发首次使用面打开同一粘性会话只留一行")
  void openUsage_concurrentFirstOpen_collapsesToOneRow() throws Exception {
    int callers = 8;
    CountDownLatch ready = new CountDownLatch(callers);
    CountDownLatch start = new CountDownLatch(1);
    List<Future<Session>> results = new ArrayList<>();
    try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int index = 0; index < callers; index++) {
        results.add(
            workers.submit(
                () -> {
                  ready.countDown();
                  if (!start.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Concurrent test did not start");
                  }
                  return sessionManager.open("web", "usage-shared", "demo", OpenIntent.USAGE);
                }));
      }
      assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      Session first = results.getFirst().get(10, TimeUnit.SECONDS);
      for (Future<Session> shared : results) {
        Session same = shared.get(10, TimeUnit.SECONDS);
        assertThat(same.id()).isEqualTo(first.id()).isEqualTo("web:usage-shared:demo");
      }
    }
    assertThat(repository.count()).isEqualTo(1);
  }

  @Test
  @DisplayName("并发显式新开每个请求各留一行")
  void openNew_concurrent_oneRowPerRequest() throws Exception {
    int callers = 8;
    CountDownLatch ready = new CountDownLatch(callers);
    CountDownLatch start = new CountDownLatch(1);
    List<Future<Session>> results = new ArrayList<>();
    try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int index = 0; index < callers; index++) {
        results.add(
            workers.submit(
                () -> {
                  ready.countDown();
                  if (!start.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Concurrent test did not start");
                  }
                  return sessionManager.open("web", "new-burst", "demo", OpenIntent.NEW);
                }));
      }
      assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      Set<String> ids = new HashSet<>();
      for (Future<Session> created : results) {
        Session session = created.get(10, TimeUnit.SECONDS);
        assertThat(session.id()).isNotEqualTo("web:new-burst:demo");
        assertThat(session.id()).startsWith("web:new-burst:demo:");
        assertThat(session.messages()).isEmpty();
        ids.add(session.id());
      }
      assertThat(ids).hasSize(callers);
    }
    assertThat(repository.count()).isEqualTo(callers);
  }

  @Test
  @DisplayName("标识拼接表达式只出现在SessionManager")
  void sessionIdExpression_existsOnlyInSessionManager() throws IOException {
    String expression = "channel + \":\" + userId + \":\" + profileName";
    List<Path> hits = new ArrayList<>();
    try (Stream<Path> walk = Files.walk(repositoryRoot())) {
      for (Path path : walk.filter(SessionManagerTest::isProductionJava).toList()) {
        if (Files.readString(path).contains(expression)) {
          hits.add(path);
        }
      }
    }
    assertThat(hits).hasSize(1);
    assertThat(hits.get(0).getFileName().toString()).isEqualTo("SessionManager.java");
  }

  private static Path repositoryRoot() {
    Path dir = Path.of("").toAbsolutePath();
    while (dir != null) {
      if (Files.isDirectory(dir.resolve("sableos-core"))
          && Files.isDirectory(dir.resolve("sableos-storage"))) {
        return dir;
      }
      dir = dir.getParent();
    }
    throw new IllegalStateException("找不到仓库根目录");
  }

  private static boolean isProductionJava(Path path) {
    String normalized = path.toString().replace('\\', '/');
    if (!normalized.endsWith(".java") || !normalized.contains("/src/main/java/")) {
      return false;
    }
    // 工作区里的 agent worktree 和编译产物会再拷一份源码，不能算第二处拼接。
    for (String segment : normalized.split("/")) {
      if (segment.equals(".agents")
          || segment.equals(".git")
          || segment.equals("target")
          || segment.equals("node_modules")) {
        return false;
      }
    }
    return true;
  }
}
