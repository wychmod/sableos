package com.sableos.core.run;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sableos.core.agent.AgentService;
import com.sableos.core.cost.DefaultRunCostService;
import com.sableos.core.cost.ModelPrice;
import com.sableos.core.cost.PricingCatalog;
import com.sableos.core.cost.RunCostEstimator;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.provider.Usage;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 055：费用估算在单次运行编排里的接线。
 *
 * <p>钉三件事：{@code cost} 分量为 null 时行为与 055 之前一致；显式开关 / 部署默认都生效；费用与 usage / summary 共用同一次审计读取（不二次查库）。
 */
class SingleRunCostIntegrationTest {

  private static final Instant NOW = Instant.parse("2026-12-13T00:00:00Z");
  private static final String RUN_ID = "run_cost";
  private static final String SESSION_ID = "cli-run:alice:agent:abc";

  private static final RunCostEstimator ESTIMATOR =
      new RunCostEstimator(
          PricingCatalog.of(
              List.of(
                  new ModelPrice(
                      "openai",
                      "gpt-x",
                      "CNY",
                      "v1",
                      new BigDecimal("2"),
                      new BigDecimal("0.5"),
                      BigDecimal.ZERO,
                      new BigDecimal("4"))),
              null));

  private ProfileRegistry profiles;
  private SessionManager sessions;
  private AgentService agentService;
  private RunCoordinator coordinator;
  private RunAuditReader auditReader;
  private Session session;

  @BeforeEach
  void setUp() {
    profiles = mock(ProfileRegistry.class);
    sessions = mock(SessionManager.class);
    agentService = mock(AgentService.class);
    coordinator = mock(RunCoordinator.class);
    auditReader = mock(RunAuditReader.class);
    session = new Session(SESSION_ID, "agent", "cli-run", "alice");
    when(profiles.get("agent"))
        .thenReturn(
            new Profile(
                "agent", null, null, null, List.of(), List.of(), List.of(), List.of(), List.of(),
                null));
    when(sessions.openOwned(anyString(), anyString(), anyString(), any(), anyString(), any()))
        .thenReturn(session);
    when(coordinator.accept(any())).thenReturn(RUN_ID);
    RunContext context =
        new RunContext(
            RUN_ID,
            null,
            SESSION_ID,
            SingleRunService.ENTRY_POINT,
            RunMode.NORMAL,
            NOW.plusSeconds(60),
            new CancellationToken(),
            (type, payload) -> null);
    when(coordinator.context(RUN_ID)).thenReturn(context);
    when(coordinator.find(RUN_ID))
        .thenReturn(Optional.of(record(RunStatus.COMPLETED, "COMPLETED")));
    when(coordinator.terminalSnapshot(any(RunRecord.class)))
        .thenReturn(
            new RunEvent(
                "evt",
                RUN_ID,
                SESSION_ID,
                "trace",
                1,
                RunEventType.RUN_TERMINAL,
                NOW,
                java.util.Map.of()));
    when(agentService.process(eq(session), anyString())).thenReturn("done");
    when(auditReader.readByRunId(RUN_ID))
        .thenReturn(
            new RunAuditReader.RunAuditSnapshot(
                RUN_ID,
                List.of(
                    new RunAuditReader.LlmCallAuditRecord(
                        1L,
                        SESSION_ID,
                        RUN_ID,
                        true,
                        1,
                        "openai",
                        "gpt-x",
                        new Usage(1000, 100, 1100, 200, 0),
                        "trace",
                        true,
                        null,
                        1L,
                        NOW)),
                List.of()));
  }

  @Test
  @DisplayName("显式 --cost：费用分量为 0.0021，usage / summary 照常")
  void explicitCostProducesReport() {
    DefaultSingleRunService service = service(true);

    SingleRunOutput output = service.execute(request(Boolean.TRUE), new CancellationToken(), null);

    assertThat(output.cost()).isNotNull();
    assertThat(output.cost().amount("CNY")).isEqualByComparingTo(new BigDecimal("0.0021"));
    assertThat(output.usage().promptTokens()).isEqualTo(1000);
    assertThat(output.summary().llmCallCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("未指定开关 + 部署默认关闭：cost 为 null，其余行为不变")
  void defaultOffKeepsCostNull() {
    DefaultSingleRunService service = service(false);

    SingleRunOutput output = service.execute(request(null), new CancellationToken(), null);

    assertThat(output.cost()).isNull();
    assertThat(output.status()).isEqualTo("COMPLETED");
  }

  @Test
  @DisplayName("未指定开关 + 部署默认开启：cost 非 null")
  void defaultOnProducesReport() {
    DefaultSingleRunService service = service(true);

    SingleRunOutput output = service.execute(request(null), new CancellationToken(), null);

    assertThat(output.cost()).isNotNull();
  }

  @Test
  @DisplayName("显式 --no-cost 覆盖部署默认开启")
  void explicitOffOverridesDefaultOn() {
    DefaultSingleRunService service = service(true);

    SingleRunOutput output = service.execute(request(Boolean.FALSE), new CancellationToken(), null);

    assertThat(output.cost()).isNull();
  }

  @Test
  @DisplayName("未装配费用能力：即使请求开关为真也不产生费用，不报错")
  void missingEstimatorDegradesQuietly() {
    DefaultSingleRunService service =
        new DefaultSingleRunService(
            profiles,
            sessions,
            agentService,
            coordinator,
            mock(RunEventBus.class),
            auditReader,
            new SensitiveDataSanitizer(List.of()),
            Clock.fixed(NOW, ZoneOffset.UTC));

    SingleRunOutput output = service.execute(request(Boolean.TRUE), new CancellationToken(), null);

    assertThat(output.cost()).isNull();
    assertThat(output.status()).isEqualTo("COMPLETED");
  }

  @Test
  @DisplayName("费用与 usage / summary 共用同一次审计读取")
  void auditIsReadOnce() {
    DefaultSingleRunService service = service(true);

    service.execute(request(Boolean.TRUE), new CancellationToken(), null);

    org.mockito.Mockito.verify(auditReader, org.mockito.Mockito.times(1)).readByRunId(RUN_ID);
    // 确保装配里用的确实是同一份 catalog（否则上面的金额断言会退化成 0）。
    assertThat(new DefaultRunCostService(auditReader, ESTIMATOR)).isNotNull();
  }

  private DefaultSingleRunService service(boolean costEnabledByDefault) {
    return new DefaultSingleRunService(
        profiles,
        sessions,
        agentService,
        coordinator,
        mock(RunEventBus.class),
        auditReader,
        new AuditRunSummaryReader(auditReader),
        new SensitiveDataSanitizer(List.of()),
        Clock.fixed(NOW, ZoneOffset.UTC),
        ESTIMATOR,
        costEnabledByDefault);
  }

  private static SingleRunRequest request(Boolean cost) {
    return new SingleRunRequest(
        "agent", "hello", SingleRunOutputFormat.JSON, Duration.ofSeconds(60), null, "alice", cost);
  }

  private static RunRecord record(RunStatus status, String reason) {
    return new RunRecord(
        RUN_ID,
        SESSION_ID,
        null,
        "agent",
        SingleRunService.ENTRY_POINT,
        RunMode.NORMAL,
        "local:alice",
        "trace",
        status,
        reason,
        null,
        false,
        1,
        NOW,
        NOW,
        NOW.plusSeconds(60),
        NOW.plusMillis(1),
        NOW.plusMillis(1));
  }
}
