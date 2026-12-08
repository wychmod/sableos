package com.sableos.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sableos.core.agent.AgentService;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.react.ReActLoop;
import com.sableos.core.run.RunStopReason;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.core.session.SessionMessage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * TD-001 单实例并发验收：创建路径不撞主键，写入路径不丢消息。
 *
 * <p>写入用例走生产的 {@link AgentService}（64 条条纹锁 + 锁内 {@code refreshFromStore}）和本模块的 {@link
 * JpaSessionManager#save}。模型循环只负责往传入的会话上追加本轮消息，存储与串行化都是真的。
 */
@SpringBootTest(classes = StorageTestApplication.class)
class SessionConcurrencyTest {

  private static final int CALLERS = 8;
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
      Path path = Files.createTempFile("sableos-session-concurrency-", ".db");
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
  @DisplayName("并发首次getOrCreate同一三元组_全部成功且库中恰好一行")
  void concurrentGetOrCreate_sameTriple_convergesToOneRow() throws Exception {
    CountDownLatch ready = new CountDownLatch(CALLERS);
    CountDownLatch start = new CountDownLatch(1);
    List<Future<Session>> results = new ArrayList<>();
    try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int index = 0; index < CALLERS; index++) {
        results.add(
            workers.submit(
                () -> {
                  ready.countDown();
                  if (!start.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("并发测试没有开始");
                  }
                  return sessionManager.getOrCreate("web", "same-user", "same-profile");
                }));
      }
      assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      Session first = results.getFirst().get(10, TimeUnit.SECONDS);
      for (Future<Session> created : results) {
        Session same = created.get(10, TimeUnit.SECONDS);
        assertThat(same.id()).isEqualTo(first.id()).isEqualTo("web:same-user:same-profile");
      }
    }
    assertThat(repository.count()).isEqualTo(1);
    assertThat(sessionManager.get("web:same-user:same-profile").orElseThrow().messages()).isEmpty();
  }

  @Test
  @DisplayName("两个写者各自追加后保存_两条消息都在库中")
  void concurrentWriters_appendThenSave_keepsBothMessages() throws Exception {
    Session created = sessionManager.getOrCreate("web", "writer", "agent");
    created.appendUserMessage("已有");
    sessionManager.save(created);
    String sessionId = created.id();

    ReActLoop loop = mock(ReActLoop.class);
    when(loop.runWithReason(any(), any(), any()))
        .thenAnswer(
            invocation -> {
              Session current = invocation.getArgument(0);
              String message = invocation.getArgument(1);
              current.appendUserMessage(message);
              return new ReActLoop.ReActOutcome.Finished("ok", RunStopReason.NATURAL);
            });
    AgentService agentService = new AgentService(registry("agent"), loop, sessionManager);

    // 入口先拿到各自的快照，再一起进入 process。没有条纹锁和锁内刷新时，后写会盖掉先写。
    Session left = sessionManager.get(sessionId).orElseThrow();
    Session right = sessionManager.get(sessionId).orElseThrow();
    assertThat(left).isNotSameAs(right);

    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);
    try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
      Future<String> first =
          workers.submit(() -> runWriter(agentService, left, "消息甲", ready, start));
      Future<String> second =
          workers.submit(() -> runWriter(agentService, right, "消息乙", ready, start));
      assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo("ok");
      assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo("ok");
    }

    Session stored = sessionManager.get(sessionId).orElseThrow();
    assertThat(stored.messages())
        .extracting(SessionMessage::content)
        .containsExactlyInAnyOrder("已有", "消息甲", "消息乙");
    assertThat(repository.count()).isEqualTo(1);
  }

  private static String runWriter(
      AgentService agentService,
      Session snapshot,
      String message,
      CountDownLatch ready,
      CountDownLatch start)
      throws InterruptedException {
    ready.countDown();
    if (!start.await(5, TimeUnit.SECONDS)) {
      throw new IllegalStateException("并发测试没有开始");
    }
    return agentService.process(snapshot, message);
  }

  private static ProfileRegistry registry(String name) {
    ProfileRegistry registry = new ProfileRegistry();
    registry.register(
        new Profile(
            name,
            "测试",
            new Profile.Identity(name, "你是助手。"),
            new Profile.ProviderRef("mock", "mock-1", null),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            new Profile.Settings(null, null)));
    return registry;
  }
}
