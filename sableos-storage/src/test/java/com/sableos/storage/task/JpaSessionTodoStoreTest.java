package com.sableos.storage.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.task.SessionTodoItem;
import com.sableos.core.task.SessionTodoStore;
import com.sableos.storage.StorageTestApplication;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * 024 / TC-024-01：会话任务清单的 SQLite 持久化、跨重启恢复、会话隔离与空列表清空。
 *
 * <p>重启用两个独立 Spring 上下文指向同一临时 SQLite 文件来模拟（进程内无任何内存缓存残留），不是清缓存后重读。
 */
class JpaSessionTodoStoreTest {

  @TempDir static Path tempDir;

  private ConfigurableApplicationContext context;

  @AfterEach
  void closeContext() {
    if (context != null) {
      context.close();
      context = null;
    }
  }

  private SessionTodoStore start(String dbName) {
    context =
        new SpringApplicationBuilder(StorageTestApplication.class)
            .web(WebApplicationType.NONE)
            .properties(
                "spring.datasource.url=jdbc:sqlite:" + tempDir.resolve(dbName),
                "spring.datasource.hikari.data-source-properties.journal_mode=WAL",
                "spring.datasource.hikari.data-source-properties.busy_timeout=5000",
                "spring.jpa.database-platform=org.hibernate.community.dialect.SQLiteDialect",
                "spring.flyway.locations=classpath:db/migration/{vendor}",
                "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type=TIMESTAMP")
            .run();
    return context.getBean(SessionTodoStore.class);
  }

  @Test
  @DisplayName("TC-024-01：写入两个会话后重启，各自清单完整恢复且互不串扰")
  void restartRestoresBothSessionsIsolated() {
    SessionTodoStore first = start("restart.db");
    first.replace(
        "sess-a",
        List.of(
            new SessionTodoItem("A1 读规格", SessionTodoItem.COMPLETED, null),
            new SessionTodoItem("A2 写迁移", SessionTodoItem.IN_PROGRESS, "正在写迁移")));
    first.replace("sess-b", List.of(new SessionTodoItem("B1 核对配置", SessionTodoItem.PENDING, null)));
    closeContext();

    SessionTodoStore second = start("restart.db");
    List<SessionTodoItem> a = second.get("sess-a");
    List<SessionTodoItem> b = second.get("sess-b");

    assertThat(a).extracting(SessionTodoItem::content).containsExactly("A1 读规格", "A2 写迁移");
    assertThat(a)
        .extracting(SessionTodoItem::status)
        .containsExactly(SessionTodoItem.COMPLETED, SessionTodoItem.IN_PROGRESS);
    assertThat(a.get(1).activeForm()).isEqualTo("正在写迁移");
    assertThat(b).extracting(SessionTodoItem::content).containsExactly("B1 核对配置");
  }

  @Test
  @DisplayName("TC-024-01：空列表只清空当前会话，另一会话不受影响")
  void emptyListClearsOnlyCurrentSession() {
    SessionTodoStore store = start("clear.db");
    store.replace("sess-a", List.of(new SessionTodoItem("A", SessionTodoItem.PENDING, null)));
    store.replace("sess-b", List.of(new SessionTodoItem("B", SessionTodoItem.PENDING, null)));

    store.replace("sess-a", List.of());

    assertThat(store.get("sess-a")).isEmpty();
    assertThat(store.get("sess-b")).extracting(SessionTodoItem::content).containsExactly("B");
  }

  @Test
  @DisplayName("整表覆盖：第二次写入后只剩新列表，条数与 JSON 同步刷新")
  void replaceOverwritesWholeList() {
    SessionTodoStore store = start("replace.db");
    store.replace(
        "sess-a",
        List.of(
            new SessionTodoItem("旧一", SessionTodoItem.PENDING, null),
            new SessionTodoItem("旧二", SessionTodoItem.COMPLETED, null)));

    store.replace("sess-a", List.of(new SessionTodoItem("新任务", SessionTodoItem.IN_PROGRESS, null)));

    assertThat(store.get("sess-a")).extracting(SessionTodoItem::content).containsExactly("新任务");
    SessionTodoEntity entity =
        context.getBean(SessionTodoRepository.class).findById("sess-a").orElseThrow();
    assertThat(entity.getItemCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("从未写入的会话返回不可变空列表，不新建行")
  void unknownSessionReturnsEmpty() {
    SessionTodoStore store = start("unknown.db");

    assertThat(store.get("never-written")).isEmpty();
    assertThat(context.getBean(SessionTodoRepository.class).count()).isZero();
  }

  @Test
  @DisplayName("入参校验：sessionId / todos 为 null 时拒绝")
  void nullArgumentsRejected() {
    SessionTodoStore store = start("guard.db");

    assertThatThrownBy(() -> store.replace(null, List.of()))
        .isInstanceOf(NullPointerException.class)
        .hasMessageContaining("sessionId");
    assertThatThrownBy(() -> store.replace("sess-a", null))
        .isInstanceOf(NullPointerException.class)
        .hasMessageContaining("todos");
    assertThatThrownBy(() -> store.get(null)).isInstanceOf(NullPointerException.class);
  }

  @Test
  @DisplayName("首次并发写同一会话：主键冲突后重读改走 UPDATE，两次都成功且只剩一行")
  void concurrentFirstWriteConvergesToSingleRow() throws Exception {
    SessionTodoStore store = start("race.db");
    // 两个调用同时读到「无行」并都走 INSERT —— 落败方主键冲突后必须换新事务重读改走 UPDATE。
    // 并发度刻意保持 2：SQLite WAL 下更高并发会反复撞 SQLITE_BUSY_SNAPSHOT，与本用例要验的竞争无关。
    int writers = 2;
    CountDownLatch ready = new CountDownLatch(writers);
    CountDownLatch start = new CountDownLatch(1);
    List<Future<?>> futures = new ArrayList<>();
    try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < writers; i++) {
        String content = "并发项-" + i;
        futures.add(
            workers.submit(
                () -> {
                  ready.countDown();
                  if (!start.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("并发测试没有开始");
                  }
                  store.replace(
                      "sess-race",
                      List.of(new SessionTodoItem(content, SessionTodoItem.PENDING, null)));
                  return null;
                }));
      }
      assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      for (Future<?> future : futures) {
        future.get(30, TimeUnit.SECONDS);
      }
    }

    assertThat(context.getBean(SessionTodoRepository.class).count()).isEqualTo(1L);
    assertThat(store.get("sess-race")).hasSize(1);
  }
}
