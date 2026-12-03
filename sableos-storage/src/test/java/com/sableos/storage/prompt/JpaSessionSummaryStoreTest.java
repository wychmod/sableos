package com.sableos.storage.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.prompt.SessionSummary;
import com.sableos.core.prompt.SessionSummaryStatus;
import com.sableos.core.prompt.SessionSummaryStore;
import com.sableos.storage.StorageTestApplication;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 019 T023：V9 摘要持久化、单 ACTIVE 不变量、重启后恢复、FAILED 不覆盖 ACTIVE。 */
@SpringBootTest(classes = StorageTestApplication.class)
class JpaSessionSummaryStoreTest {

  private static final String DB_URL = "jdbc:sqlite:" + tempDbPath();
  private static final String SESSION = "web:alice:daily";

  @DynamicPropertySource
  static void overrideDatasource(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> DB_URL);
    registry.add(
        "spring.jpa.database-platform", () -> "org.hibernate.community.dialect.SQLiteDialect");
    registry.add("spring.flyway.locations", () -> "classpath:db/migration/{vendor}");
    registry.add(
        "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type", () -> "TIMESTAMP");
  }

  private static String tempDbPath() {
    try {
      Path path = Files.createTempFile("sableos-session-summary-", ".db");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Autowired private JpaSessionSummaryStore store;
  @Autowired private SessionSummaryRepository repository;
  @Autowired private JdbcTemplate jdbcTemplate;

  @BeforeEach
  void clean() {
    repository.deleteAll();
  }

  @Test
  @DisplayName("第一次保存即ACTIVE版本1，重启后（新读取）仍可恢复")
  void persistAndRestoreAcrossRestart() {
    SessionSummary saved = store.saveActive(active("摘要正文", 4, 3L, "digest-1"));

    assertThat(saved.status()).isEqualTo(SessionSummaryStatus.ACTIVE);
    assertThat(saved.summaryVersion()).isEqualTo(1);
    assertThat(saved.id()).isNotNull();

    // 模拟重启：直接走另一条读取路径（findLatestActive 重新查库）
    SessionSummary restored = store.findLatestActive(SESSION).orElseThrow();
    assertThat(restored.summaryText()).isEqualTo("摘要正文");
    assertThat(restored.coveredUntilIndex()).isEqualTo(4);
    assertThat(restored.coveredDigest()).isEqualTo("digest-1");
    assertThat(restored.historyVersion()).isEqualTo(3L);
    // 018 运行关联随摘要一起持久化（FR-006）
    assertThat(restored.runId()).isEqualTo("run-1");
  }

  @Test
  @DisplayName("新ACTIVE入单事务把旧ACTIVE置SUPERSEDED，同会话至多一条ACTIVE")
  void saveActive_supersedesPreviousAndKeepsSingleActive() {
    store.saveActive(active("第一版", 4, 1L, "d1"));
    SessionSummary second = store.saveActive(active("第二版", 8, 2L, "d2"));

    assertThat(second.summaryVersion()).isEqualTo(2);
    assertThat(store.findLatestActive(SESSION).orElseThrow().summaryText()).isEqualTo("第二版");
    long activeCount =
        store.listBySession(SESSION).stream()
            .filter(summary -> summary.status() == SessionSummaryStatus.ACTIVE)
            .count();
    assertThat(activeCount).isEqualTo(1);
    assertThat(store.listBySession(SESSION))
        .extracting(SessionSummary::status)
        .containsExactly(SessionSummaryStatus.ACTIVE, SessionSummaryStatus.SUPERSEDED);
  }

  @Test
  @DisplayName("FAILED记录只追加，不覆盖既有ACTIVE；错误信息经CRLF净化")
  void recordFailure_doesNotTouchActive() {
    SessionSummary active = store.saveActive(active("有效摘要", 4, 1L, "d1"));

    SessionSummary failed =
        store.recordFailure(
            new SessionSummaryStore.RecordSummaryFailureCommand(
                SESSION, 2L, 9, "d9", "run-2", null, "上游失败\r\n第二行"));

    assertThat(failed.status()).isEqualTo(SessionSummaryStatus.FAILED);
    assertThat(failed.runId()).isEqualTo("run-2");
    assertThat(failed.errorMessage()).isEqualTo("上游失败__第二行");
    SessionSummary stillActive = store.findLatestActive(SESSION).orElseThrow();
    assertThat(stillActive.id()).isEqualTo(active.id());
    assertThat(stillActive.summaryText()).isEqualTo(active.summaryText());
    assertThat(stillActive.summaryVersion()).isEqualTo(active.summaryVersion());
    assertThat(store.listBySession(SESSION)).hasSize(2);
  }

  @Test
  @DisplayName("markInvalidated把ACTIVE置INVALIDATED，此后无ACTIVE可用")
  void markInvalidated_removesFromActiveSet() {
    SessionSummary saved = store.saveActive(active("会失效", 4, 1L, "d1"));

    store.markInvalidated(saved.id(), "history_version_or_digest_mismatch");

    assertThat(store.findLatestActive(SESSION)).isEmpty();
    List<SessionSummary> all = store.listBySession(SESSION);
    assertThat(all).hasSize(1);
    assertThat(all.get(0).status()).isEqualTo(SessionSummaryStatus.INVALIDATED);
    // sessions 表不受影响（本表只记录摘要生命周期）
    assertThat(
            jdbcTemplate.queryForObject(
                "select count(*) from session_summaries where session_id = ?",
                Integer.class,
                SESSION))
        .isEqualTo(1);
  }

  private static SessionSummaryStore.SaveActiveSummaryCommand active(
      String text, int coveredUntil, long historyVersion, String digest) {
    return new SessionSummaryStore.SaveActiveSummaryCommand(
        SESSION,
        historyVersion,
        coveredUntil,
        digest,
        text,
        Math.max(1, text.length() / 2),
        "run-1",
        null);
  }
}
