package com.sableos.storage.preflight;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import com.sableos.core.preflight.PreflightAcceptancePort;
import com.sableos.core.preflight.PreflightConfigSource;
import com.sableos.core.preflight.PreflightDetails;
import com.sableos.core.preflight.PreflightPreview;
import com.sableos.core.preflight.PreflightRun;
import com.sableos.core.preflight.PreflightStore;
import com.sableos.core.preflight.TestDeliveryResult;
import com.sableos.core.run.MutableClock;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunEventBus;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunStatus;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.security.SessionVisibility;
import com.sableos.core.session.SessionManager;
import com.sableos.storage.JpaRunStore;
import com.sableos.storage.JpaSessionManager;
import com.sableos.storage.RunRepository;
import com.sableos.storage.StorageTestApplication;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;

/** 030 P0：试跑受理事务的回滚补偿（V18 写入失败时不留会话 / 018 行 / 活跃运行），以及失败后新运行仍能按时超时。 */
@SpringBootTest(classes = StorageTestApplication.class)
class JpaPreflightAcceptancePortTest {

  private static final String DB_URL = "jdbc:sqlite:" + tempDbPath() + "?foreign_keys=on";
  private static final String PROFILE = "weather-daily";
  private static final String OWNER = "operator";
  private static final Instant START = Instant.parse("2026-12-06T03:00:00Z");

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
      Path path = Files.createTempFile("sableos-preflight-accept-", ".db");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Autowired private JpaPreflightStore preflightStore;
  @Autowired private JpaSessionManager sessions;
  @Autowired private RunRepository runRepository;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private JdbcTemplate jdbcTemplate;

  private MutableClock clock;
  private RunCoordinator coordinator;

  @BeforeEach
  void setUp() {
    jdbcTemplate.update("delete from preflight_runs");
    jdbcTemplate.update("delete from runs");
    jdbcTemplate.update("delete from sessions");
    clock = new MutableClock(START);
    coordinator =
        new RunCoordinator(
            new JpaRunStore(runRepository),
            new RunEventBus(16),
            clock,
            Duration.ofSeconds(60),
            new SensitiveDataSanitizer(List.of()),
            false);
  }

  @Test
  @DisplayName("V18 写入失败整体回滚：无会话、无运行行、未登记活跃；之后的新运行仍按时超时")
  void extensionFailureRollsBackAndLaterRunsStillTimeOut() {
    PreflightStore failingStore = mock(PreflightStore.class);
    doThrow(new IllegalStateException("V18 insert failed"))
        .when(failingStore)
        .insert(any(PreflightRun.class));
    JpaPreflightAcceptancePort failingPort =
        new JpaPreflightAcceptancePort(coordinator, failingStore, transactionManager);

    AtomicReference<String> failedSessionId = new AtomicReference<>();
    String failedRunId = "run_preflight_failed";
    assertThatThrownBy(() -> failingPort.accept(acceptance(failedRunId, failedSessionId)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("V18 insert failed");

    assertThat(failedSessionId.get()).isNotNull();
    assertThat(count("select count(*) from sessions where session_id = ?", failedSessionId.get()))
        .isZero();
    assertThat(count("select count(*) from runs where run_id = ?", failedRunId)).isZero();
    assertThat(count("select count(*) from preflight_runs where run_id = ?", failedRunId)).isZero();
    assertThat(coordinator.find(failedRunId)).isEmpty();
    // 没有活跃句柄：非活跃路径遇到缺失行返回「未迁移」，而不是合成终态或抛异常。
    assertThat(coordinator.timeout(failedRunId)).isNull();

    JpaPreflightAcceptancePort port =
        new JpaPreflightAcceptancePort(coordinator, preflightStore, transactionManager);
    AtomicReference<String> sessionId = new AtomicReference<>();
    String runId = "run_preflight_ok";
    PreflightAcceptancePort.Accepted accepted = port.accept(acceptance(runId, sessionId));
    assertThat(accepted.record().status()).isEqualTo(RunStatus.ACCEPTED);
    assertThat(count("select count(*) from sessions where session_id = ?", sessionId.get()))
        .isEqualTo(1);
    assertThat(count("select count(*) from runs where run_id = ?", runId)).isEqualTo(1);
    assertThat(count("select count(*) from preflight_runs where run_id = ?", runId)).isEqualTo(1);

    clock.advance(Duration.ofSeconds(61));
    coordinator.sweepExpiredRuns();

    assertThat(coordinator.find(runId).orElseThrow().status()).isEqualTo(RunStatus.TIMED_OUT);
    coordinator.close();
  }

  private PreflightAcceptancePort.Acceptance acceptance(
      String runId, AtomicReference<String> sessionId) {
    return new PreflightAcceptancePort.Acceptance(
        runId,
        extension(runId),
        () ->
            sessions.openOwned(
                "preflight",
                OWNER,
                PROFILE,
                SessionManager.OpenIntent.NEW,
                OWNER,
                SessionVisibility.PROTECTED),
        session -> {
          sessionId.set(session.id());
          return new RunCoordinator.Request(
              session.id(),
              PROFILE,
              RunCoordinator.PREFLIGHT_ENTRY_POINT,
              RunMode.PREFLIGHT,
              OWNER,
              "trace-preflight",
              Duration.ofSeconds(60),
              null);
        });
  }

  private static PreflightRun extension(String runId) {
    return new PreflightRun(
        runId,
        "cfg_test",
        START,
        PreflightConfigSource.REGISTERED,
        "preflight-v1",
        PreflightPreview.EMPTY,
        PreflightDetails.EMPTY,
        TestDeliveryResult.notRequested(),
        START);
  }

  private int count(String sql, Object... args) {
    Integer value = jdbcTemplate.queryForObject(sql, Integer.class, args);
    return value == null ? 0 : value;
  }
}
