package com.sableos.core.run;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.sableos.core.agent.AgentService;
import com.sableos.core.interaction.SessionBusyException;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.provider.Usage;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.security.SessionVisibility;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.core.task.SessionTodoItem;
import com.sableos.core.task.SessionTodoStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class DefaultSingleRunServiceTest {

  private static final Instant NOW = Instant.parse("2026-12-03T00:00:00Z");
  private static final String RUN_ID = "run_test";
  private static final String SESSION_ID = "cli-run:alice:agent:abc";

  private ProfileRegistry profiles;
  private SessionManager sessions;
  private AgentService agentService;
  private RunCoordinator coordinator;
  private RunEventBus bus;
  private RunAuditReader auditReader;
  private DefaultSingleRunService service;
  private Session session;

  @BeforeEach
  void setUp() {
    profiles = mock(ProfileRegistry.class);
    sessions = mock(SessionManager.class);
    agentService = mock(AgentService.class);
    coordinator = mock(RunCoordinator.class);
    bus = mock(RunEventBus.class);
    auditReader = mock(RunAuditReader.class);
    service =
        new DefaultSingleRunService(
            profiles,
            sessions,
            agentService,
            coordinator,
            bus,
            auditReader,
            new SensitiveDataSanitizer(List.of()),
            Clock.fixed(NOW, ZoneOffset.UTC));
    session = new Session(SESSION_ID, "agent", "cli-run", "alice");
    when(profiles.get("agent"))
        .thenReturn(
            new Profile(
                "agent", null, null, null, List.of(), List.of(), List.of(), List.of(), List.of(),
                null));
    when(sessions.openOwned(anyString(), anyString(), anyString(), any(), anyString(), any()))
        .thenReturn(session);
    when(bus.subscribe(eq(RUN_ID), any())).thenReturn(() -> {});
    when(coordinator.accept(any())).thenReturn(RUN_ID);
    com.sableos.core.run.RunContext context =
        new com.sableos.core.run.RunContext(
            RUN_ID,
            null,
            SESSION_ID,
            SingleRunService.ENTRY_POINT,
            RunMode.NORMAL,
            NOW.plusSeconds(60),
            new CancellationToken(),
            (type, payload) -> null);
    when(coordinator.context(RUN_ID)).thenReturn(context);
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
                        "stub",
                        "model",
                        new Usage(10, 5, 15, 0, null),
                        "trace",
                        true,
                        null,
                        10L,
                        NOW)),
                List.of()));
  }

  @Test
  void successCreatesNewCliRunSessionAndForwardsEnrichedTerminal() {
    when(agentService.process(session, "hello")).thenReturn("world");
    when(coordinator.find(RUN_ID))
        .thenReturn(java.util.Optional.of(record(RunStatus.COMPLETED, "COMPLETED", null)));
    RunEvent terminal =
        new RunEvent(
            "evt",
            RUN_ID,
            SESSION_ID,
            "trace",
            2,
            RunEventType.RUN_TERMINAL,
            NOW,
            java.util.Map.of("status", "COMPLETED"));
    when(coordinator.terminalSnapshot(any(RunRecord.class))).thenReturn(terminal);
    List<RunEvent> events = new ArrayList<>();

    SingleRunOutput output =
        service.execute(request("hello", null), new CancellationToken(), events::add);

    assertThat(output.status()).isEqualTo("COMPLETED");
    assertThat(output.exitCode()).isZero();
    assertThat(output.reply()).isEqualTo("world");
    assertThat(output.runId()).isEqualTo(RUN_ID);
    assertThat(output.sessionId()).isEqualTo(SESSION_ID);
    assertThat(output.traceId()).isEqualTo("trace");
    assertThat(output.usage().promptTokens()).isEqualTo(10);
    assertThat(output.usage().cacheReadTokens()).isZero();
    assertThat(output.usage().missingFields()).containsExactly("cacheWriteTokens");
    assertThat(events).hasSize(1);
    assertThat(events.get(0).payload()).containsEntry("reply", "world");
    assertThat(events.get(0).payload()).containsKey("usage");
    // 035：摘要与 usage 同源，随唯一 RUN_TERMINAL 一起下发。
    assertThat(output.summary()).isNotNull();
    assertThat(output.summary().llmCallCount()).isEqualTo(1);
    assertThat(output.summary().attemptCount()).isEqualTo(1);
    assertThat(output.summary().retryCount()).isZero();
    assertThat(events.get(0).payload()).containsKey("summary");
    verify(sessions)
        .openOwned(
            "cli-run",
            "alice",
            "agent",
            SessionManager.OpenIntent.NEW,
            "local:alice",
            SessionVisibility.UNPROTECTED);
    verify(sessions, never()).get(anyString());
  }

  @Test
  void explicitSessionIsReusedWithoutCreatingOne() {
    Session existing = new Session("web:alice:agent", "agent", "web", "alice");
    when(sessions.get("web:alice:agent")).thenReturn(java.util.Optional.of(existing));
    when(agentService.process(existing, "hello")).thenReturn("world");
    when(coordinator.find(RUN_ID))
        .thenReturn(java.util.Optional.of(record(RunStatus.COMPLETED, "COMPLETED", null)));
    when(coordinator.terminalSnapshot(any(RunRecord.class)))
        .thenReturn(
            new RunEvent(
                "evt",
                RUN_ID,
                "web:alice:agent",
                "trace",
                2,
                RunEventType.RUN_TERMINAL,
                NOW,
                java.util.Map.of()));

    SingleRunOutput output =
        service.execute(request("hello", "web:alice:agent"), new CancellationToken(), null);

    assertThat(output.status()).isEqualTo("COMPLETED");
    verify(sessions, never())
        .openOwned(anyString(), anyString(), anyString(), any(), anyString(), any());
  }

  @Test
  void unknownAgentIsRejectedBeforeAnySessionOrRun() {
    when(profiles.get("ghost")).thenReturn(null);

    SingleRunOutput output =
        service.execute(request("hello", null, "ghost"), new CancellationToken(), null);

    assertThat(output.status()).isEqualTo("REJECTED");
    assertThat(output.exitCode()).isEqualTo(2);
    assertThat(output.runId()).isNull();
    assertThat(output.error().code()).isEqualTo(SingleRunError.AGENT_NOT_FOUND);
    verify(sessions, never())
        .openOwned(anyString(), anyString(), anyString(), any(), anyString(), any());
    verify(coordinator, never()).accept(any());
  }

  @Test
  void missingSessionIsRejectedBeforeAnyRun() {
    when(sessions.get("nope")).thenReturn(java.util.Optional.empty());

    SingleRunOutput output =
        service.execute(request("hello", "nope"), new CancellationToken(), null);

    assertThat(output.status()).isEqualTo("REJECTED");
    assertThat(output.error().code()).isEqualTo(SingleRunError.SESSION_NOT_FOUND);
    verify(coordinator, never()).accept(any());
  }

  @Test
  void sessionAgentMismatchIsRejectedBeforeAnyRun() {
    when(sessions.get("web:alice:other"))
        .thenReturn(java.util.Optional.of(new Session("web:alice:other", "other", "web", "alice")));

    SingleRunOutput output =
        service.execute(request("hello", "web:alice:other"), new CancellationToken(), null);

    assertThat(output.status()).isEqualTo("REJECTED");
    assertThat(output.error().code()).isEqualTo(SingleRunError.SESSION_AGENT_MISMATCH);
    verify(coordinator, never()).accept(any());
  }

  @Test
  void busySessionIsRejectedBeforeAnyRunStarts() {
    when(coordinator.accept(any()))
        .thenThrow(new SessionBusyException(SESSION_ID, "run_waiting", "req_waiting"));

    SingleRunOutput output = service.execute(request("hello", null), new CancellationToken(), null);

    assertThat(output.status()).isEqualTo("REJECTED");
    assertThat(output.exitCode()).isEqualTo(2);
    assertThat(output.runId()).isNull();
    assertThat(output.error().code()).isEqualTo(SingleRunError.SESSION_BUSY);
    verify(agentService, never()).process(any(), any());
  }

  @Test
  void invisibleRunRecordAfterAcceptFailsWithRetainedIdsAndTerminal() {
    when(agentService.process(session, "hello")).thenReturn("");
    when(coordinator.find(RUN_ID)).thenReturn(java.util.Optional.empty());
    List<RunEvent> events = new ArrayList<>();

    SingleRunOutput output =
        service.execute(request("hello", null), new CancellationToken(), events::add);

    assertThat(output.status()).isEqualTo("FAILED");
    assertThat(output.exitCode()).isEqualTo(1);
    assertThat(output.error().code()).isEqualTo(SingleRunError.EXECUTION_FAILED);
    assertThat(output.runId()).isEqualTo(RUN_ID);
    assertThat(output.sessionId()).isEqualTo(SESSION_ID);
    assertThat(output.traceId()).isNotBlank();
    assertThat(events).hasSize(1);
    assertThat(events.get(0).type()).isEqualTo(RunEventType.RUN_TERMINAL);
    assertThat(events.get(0).payload()).containsEntry("status", "FAILED");
    assertThat(events.get(0).payload()).containsEntry("exitCode", 1);
  }

  @Test
  void unattendedFailureMapsToStableErrorCode() {
    when(agentService.process(session, "hello"))
        .thenThrow(
            new UnattendedInteractionException(
                "QUESTION", "ask_user", "当前渠道不支持向用户提问或人工审批（无人值守模式）"));
    when(coordinator.find(RUN_ID))
        .thenReturn(
            java.util.Optional.of(
                record(
                    RunStatus.FAILED,
                    UnattendedInteractionException.REASON_CODE,
                    "当前渠道不支持向用户提问或人工审批（无人值守模式）")));

    SingleRunOutput output = service.execute(request("hello", null), new CancellationToken(), null);

    assertThat(output.status()).isEqualTo("FAILED");
    assertThat(output.exitCode()).isEqualTo(1);
    assertThat(output.error().code()).isEqualTo(SingleRunError.UNATTENDED_INTERACTION_UNSUPPORTED);
  }

  @Test
  void ruleFileTooLargeUsesStableErrorCode() {
    when(agentService.process(session, "hello"))
        .thenThrow(
            new com.sableos.core.context.ContextRuleFileTooLargeException("AGENTS.md", 1024));
    when(coordinator.find(RUN_ID))
        .thenReturn(
            java.util.Optional.of(
                record(
                    RunStatus.FAILED,
                    com.sableos.core.context.ContextRuleFileTooLargeException.ERROR_CODE,
                    "系统消息规则文件超过单文件字节上限：file=AGENTS.md limit=1024 bytes")));

    SingleRunOutput output = service.execute(request("hello", null), new CancellationToken(), null);

    assertThat(output.status()).isEqualTo("FAILED");
    assertThat(output.error().code())
        .isEqualTo(com.sableos.core.context.ContextRuleFileTooLargeException.ERROR_CODE);
    assertThat(output.error().message()).contains("AGENTS.md");
  }

  @Test
  // 035：运行行完全不可见时没有可归属的审计，摘要保持 null——不伪造零值，也不在终态负载里塞空摘要。
  void failAfterAcceptWithoutVisibleRunOmitsSummary() {
    when(agentService.process(session, "hello")).thenReturn("");
    when(coordinator.find(RUN_ID)).thenReturn(java.util.Optional.empty());
    List<RunEvent> events = new ArrayList<>();

    SingleRunOutput output =
        service.execute(request("hello", null), new CancellationToken(), events::add);

    assertThat(output.status()).isEqualTo("FAILED");
    assertThat(output.summary()).isNull();
    assertThat(events).hasSize(1);
    assertThat(events.get(0).payload()).doesNotContainKey("summary");
  }

  @Test
  void timeoutAndCancellationUseDistinctExitCodes() {
    when(agentService.process(any(), any())).thenReturn("");
    when(coordinator.find(RUN_ID))
        .thenReturn(java.util.Optional.of(record(RunStatus.TIMED_OUT, "DEADLINE_EXCEEDED", "超时")));
    when(coordinator.terminalSnapshot(any(RunRecord.class)))
        .thenReturn(
            new RunEvent(
                "evt",
                RUN_ID,
                SESSION_ID,
                "trace",
                2,
                RunEventType.RUN_TERMINAL,
                NOW,
                java.util.Map.of()));

    SingleRunOutput timedOut =
        service.execute(request("hello", null), new CancellationToken(), null);

    assertThat(timedOut.exitCode()).isEqualTo(124);
    assertThat(timedOut.error().code()).isEqualTo(SingleRunError.RUN_TIMED_OUT);

    when(coordinator.find(RUN_ID))
        .thenReturn(java.util.Optional.of(record(RunStatus.CANCELLED, "USER_CANCELLED", null)));
    SingleRunOutput cancelled =
        service.execute(request("hello", null), new CancellationToken(), null);

    assertThat(cancelled.exitCode()).isEqualTo(130);
    assertThat(cancelled.error().code()).isEqualTo(SingleRunError.RUN_CANCELLED);
  }

  /** 056：带清单存储的装配，用于验证 v2 结果详情与 JSONL payload 分支。 */
  private DefaultSingleRunService serviceWithTodos(SessionTodoStore store) {
    return new DefaultSingleRunService(
        profiles,
        sessions,
        agentService,
        coordinator,
        bus,
        auditReader,
        null,
        new SensitiveDataSanitizer(List.of()),
        Clock.fixed(NOW, ZoneOffset.UTC),
        null,
        false,
        null,
        store);
  }

  @Test
  @DisplayName("056：旧 json 的 RUN_TERMINAL payload 不含 outcome 键")
  void jsonV1TerminalPayloadHasNoOutcome() {
    when(agentService.process(session, "hello")).thenReturn("world");
    when(coordinator.find(RUN_ID))
        .thenReturn(java.util.Optional.of(record(RunStatus.COMPLETED, "COMPLETED", null)));
    when(coordinator.terminalSnapshot(any(RunRecord.class)))
        .thenReturn(
            new RunEvent(
                "evt",
                RUN_ID,
                SESSION_ID,
                "trace",
                2,
                RunEventType.RUN_TERMINAL,
                NOW,
                java.util.Map.of("status", "COMPLETED")));
    List<RunEvent> events = new ArrayList<>();

    SingleRunOutput output =
        service.execute(
            request("hello", null, "agent", SingleRunOutputFormat.JSONL, false),
            new CancellationToken(),
            events::add);

    assertThat(output.outcome()).isNull();
    assertThat(output.exitCode()).isZero();
    assertThat(events).hasSize(1);
    assertThat(events.get(0).payload()).doesNotContainKey("outcome");
  }

  @Test
  @DisplayName("056：json2 的 RUN_TERMINAL payload 追加 outcome；PARTIAL 默认仍退出 0")
  void jsonV2TerminalPayloadCarriesOutcomeAndStaysExitZero() {
    SessionTodoStore store = mock(SessionTodoStore.class);
    when(store.get(SESSION_ID)).thenReturn(List.of());
    when(agentService.process(session, "hello")).thenReturn("已达上限");
    when(coordinator.find(RUN_ID))
        .thenReturn(java.util.Optional.of(record(RunStatus.COMPLETED, "MAX_ITERATIONS", null)));
    when(coordinator.terminalSnapshot(any(RunRecord.class)))
        .thenReturn(
            new RunEvent(
                "evt",
                RUN_ID,
                SESSION_ID,
                "trace",
                2,
                RunEventType.RUN_TERMINAL,
                NOW,
                java.util.Map.of("status", "COMPLETED")));
    List<RunEvent> events = new ArrayList<>();

    SingleRunOutput output =
        serviceWithTodos(store)
            .execute(
                request("hello", null, "agent", SingleRunOutputFormat.JSONL_V2, false),
                new CancellationToken(),
                events::add);

    assertThat(output.outcome().outcome()).isEqualTo(SingleRunOutcome.PARTIAL);
    assertThat(output.outcome().stopReason()).isEqualTo("MAX_ITERATIONS");
    assertThat(output.exitCode()).isZero();
    assertThat(events).hasSize(1);
    assertThat(events.get(0).payload()).containsKey("outcome");
    assertThat(events.get(0).payload().get("outcome")).isEqualTo(output.outcome());
  }

  @Test
  @DisplayName("056：json2 + --exit-on-partial 把 PARTIAL 映射为退出码 3，与 JSON 字段同源")
  void exitOnPartialMapsPartialToThree() {
    SessionTodoStore store = mock(SessionTodoStore.class);
    when(store.get(SESSION_ID)).thenReturn(List.of());
    when(agentService.process(session, "hello")).thenReturn("已连续失败");
    when(coordinator.find(RUN_ID))
        .thenReturn(java.util.Optional.of(record(RunStatus.COMPLETED, "REPEATED_FAILURE", null)));

    SingleRunOutput output =
        serviceWithTodos(store)
            .execute(
                request("hello", null, "agent", SingleRunOutputFormat.JSON_V2, true),
                new CancellationToken(),
                null);

    assertThat(output.outcome().outcome()).isEqualTo(SingleRunOutcome.PARTIAL);
    assertThat(output.exitCode()).isEqualTo(SingleRunExitCode.PARTIAL.code()).isEqualTo(3);
  }

  @Test
  @DisplayName("056：旧格式 + exitOnPartial 在服务层同样被拒绝（退出码 2，零受理）")
  void legacyFormatWithExitOnPartialIsRejected() {
    SingleRunOutput output =
        service.execute(
            new SingleRunRequest(
                "agent",
                "hello",
                SingleRunOutputFormat.JSON,
                Duration.ofSeconds(60),
                null,
                "alice",
                null,
                Boolean.TRUE),
            new CancellationToken(),
            null);

    assertThat(output.status()).isEqualTo("REJECTED");
    assertThat(output.exitCode()).isEqualTo(SingleRunExitCode.INPUT_ERROR.code());
    assertThat(output.outcome().outcome()).isEqualTo(SingleRunOutcome.REJECTED);
    verify(agentService, never()).process(any(), any());
    verify(coordinator, never()).accept(any());
  }

  @Test
  @DisplayName("056：取消时未完成待办不改变 outcome，也不读清单")
  void cancelledKeepsOutcomeAndSkipsTodos() {
    SessionTodoStore store = mock(SessionTodoStore.class);
    when(agentService.process(any(), any())).thenReturn("");
    when(coordinator.find(RUN_ID))
        .thenReturn(java.util.Optional.of(record(RunStatus.CANCELLED, "USER_CANCELLED", null)));

    SingleRunOutput output =
        serviceWithTodos(store)
            .execute(
                request("hello", null, "agent", SingleRunOutputFormat.JSON_V2, false),
                new CancellationToken(),
                null);

    assertThat(output.outcome().outcome()).isEqualTo(SingleRunOutcome.CANCELLED);
    assertThat(output.outcome().taskSource()).isEqualTo(SingleRunTaskSource.NOT_CHECKED);
    verify(store, never()).get(anyString());
  }

  @Test
  @DisplayName("056：声称完成但待办未完成时 completed=false，且退出码仍为 0")
  void claimedCompletionWithPendingTodosIsNotCompleted() {
    SessionTodoStore store = mock(SessionTodoStore.class);
    when(store.get(SESSION_ID))
        .thenReturn(List.of(new SessionTodoItem("还没做完", SessionTodoItem.PENDING, null)));
    when(agentService.process(session, "hello")).thenReturn("完成了");
    when(coordinator.find(RUN_ID))
        .thenReturn(java.util.Optional.of(record(RunStatus.COMPLETED, "COMPLETED", null)));

    SingleRunOutput output =
        serviceWithTodos(store)
            .execute(
                request("hello", null, "agent", SingleRunOutputFormat.JSON_V2, false),
                new CancellationToken(),
                null);

    assertThat(output.outcome().outcome()).isEqualTo(SingleRunOutcome.COMPLETED);
    assertThat(output.outcome().completed()).isFalse();
    assertThat(output.outcome().incompleteReasons()).hasSize(1);
    assertThat(output.exitCode()).isZero();
  }

  private static SingleRunRequest request(String message, String sessionId) {
    return request(message, sessionId, "agent");
  }

  private static SingleRunRequest request(
      String message,
      String sessionId,
      String agent,
      SingleRunOutputFormat format,
      boolean exitOnPartial) {
    return new SingleRunRequest(
        agent,
        message,
        format,
        Duration.ofSeconds(60),
        sessionId,
        "alice",
        null,
        exitOnPartial ? Boolean.TRUE : null);
  }

  private static SingleRunRequest request(String message, String sessionId, String agent) {
    return new SingleRunRequest(
        agent, message, SingleRunOutputFormat.JSON, Duration.ofSeconds(60), sessionId, "alice");
  }

  private static RunRecord record(RunStatus status, String reason, String error) {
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
        error,
        false,
        2,
        NOW,
        NOW,
        NOW.plusSeconds(60),
        NOW.plusMillis(250),
        NOW.plusMillis(250));
  }
}
