package com.sableos.core.run;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.sableos.core.agent.AgentService;
import com.sableos.core.checkpoint.DefaultResumePreflight;
import com.sableos.core.checkpoint.RunCheckpointService;
import com.sableos.core.checkpoint.RunResumePlanner;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 057：{@code DefaultSingleRunService} 的恢复分支——拒绝路径与「用新 runId 接手 + 预算继承」。 */
class DefaultSingleRunServiceResumeTest {

  private static final Instant NOW = Instant.parse("2026-12-13T00:00:00Z");
  private static final String RUN_ID = "run_new";
  private static final String ORIGINAL_RUN_ID = "run_original";
  private static final String SESSION_ID = "cli-run:alice:agent:abc";

  private ProfileRegistry profiles;
  private SessionManager sessions;
  private AgentService agentService;
  private RunCoordinator coordinator;
  private RunResumePlanner planner;
  private RunCheckpointService checkpoints;
  private DefaultSingleRunService service;
  private Session session;

  @BeforeEach
  void setUp() {
    profiles = mock(ProfileRegistry.class);
    sessions = mock(SessionManager.class);
    agentService = mock(AgentService.class);
    coordinator = mock(RunCoordinator.class);
    planner = mock(RunResumePlanner.class);
    checkpoints = mock(RunCheckpointService.class);
    service =
        new DefaultSingleRunService(
            profiles,
            sessions,
            agentService,
            coordinator,
            mock(RunEventBus.class),
            mock(RunAuditReader.class),
            new SensitiveDataSanitizer(List.of()),
            Clock.fixed(NOW, ZoneOffset.UTC));
    service.installResumePlanner(planner);
    service.installCheckpointService(checkpoints);
    session = new Session(SESSION_ID, "agent", "cli-run", "alice");
    session.appendUserMessage("读文件，改文件，跑测试");
    when(profiles.get("agent"))
        .thenReturn(
            new Profile(
                "agent", null, null, null, List.of(), List.of(), List.of(), List.of(), List.of(),
                null));
  }

  @Test
  @DisplayName("未安装恢复编排器时明确拒绝，绝不静默按新任务执行")
  void withoutPlannerResumeIsUnavailable() {
    DefaultSingleRunService bare =
        new DefaultSingleRunService(
            profiles,
            sessions,
            agentService,
            coordinator,
            mock(RunEventBus.class),
            mock(RunAuditReader.class),
            new SensitiveDataSanitizer(List.of()),
            Clock.fixed(NOW, ZoneOffset.UTC));

    SingleRunOutput output =
        bare.execute(
            SingleRunRequest.resumeOf(
                "agent", ORIGINAL_RUN_ID, SingleRunOutputFormat.JSON, "alice"),
            new CancellationToken(),
            null);

    assertThat(output.status()).isEqualTo("REJECTED");
    assertThat(output.exitCode()).isEqualTo(2);
    assertThat(output.error().code()).isEqualTo(SingleRunError.RESUME_UNAVAILABLE);
    verify(agentService, never()).process(any(), any());
  }

  @Test
  @DisplayName("规划被拒时不产生运行、不打开会话")
  void rejectedPlanCreatesNothing() {
    when(planner.plan(ORIGINAL_RUN_ID))
        .thenReturn(
            new RunResumePlanner.Rejected(DefaultResumePreflight.REASON_NOT_RESUMABLE, "已有结论"));

    SingleRunOutput output =
        service.execute(
            SingleRunRequest.resumeOf(
                "agent", ORIGINAL_RUN_ID, SingleRunOutputFormat.JSON, "alice"),
            new CancellationToken(),
            null);

    assertThat(output.exitCode()).isEqualTo(2);
    assertThat(output.error().code()).isEqualTo(DefaultResumePreflight.REASON_NOT_RESUMABLE);
    verify(coordinator, never()).accept(any());
    verify(sessions, never()).openOwned(any(), any(), any(), any(), any(), any());
  }

  @Test
  @DisplayName("恢复受理新 runId，预算取快照剩余值，并走 resumeFromCheckpoint 而不是 process")
  void resumeAcceptsNewRunWithInheritedBudget() {
    when(planner.plan(ORIGINAL_RUN_ID))
        .thenReturn(
            new RunResumePlanner.Planned(
                ORIGINAL_RUN_ID, originalRecord(), session, 12_500L, 1, false));
    RunCoordinator.Request[] captured = new RunCoordinator.Request[1];
    when(coordinator.accept(any()))
        .thenAnswer(
            invocation -> {
              captured[0] = invocation.getArgument(0);
              return RUN_ID;
            });
    com.sableos.core.run.RunContext context =
        new com.sableos.core.run.RunContext(
            RUN_ID,
            null,
            SESSION_ID,
            SingleRunService.ENTRY_POINT,
            RunMode.NORMAL,
            NOW.plusMillis(12_500L),
            new CancellationToken(),
            (type, payload) -> null);
    when(coordinator.context(RUN_ID)).thenReturn(context);
    when(agentService.resumeFromCheckpoint(session, RUN_ID, java.util.Set.of()))
        .thenReturn("已恢复并完成");
    when(coordinator.find(RUN_ID)).thenReturn(Optional.of(completedRecord()));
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

    SingleRunOutput output =
        service.execute(
            SingleRunRequest.resumeOf(
                "agent", ORIGINAL_RUN_ID, SingleRunOutputFormat.JSON, "alice"),
            new CancellationToken(),
            null);

    assertThat(output.status()).isEqualTo("COMPLETED");
    assertThat(output.reply()).isEqualTo("已恢复并完成");
    // 预算继承：新运行的 timeout 必须等于快照里的剩余预算，而不是重新给满 60s。
    assertThat(captured[0].timeout()).isEqualTo(Duration.ofMillis(12_500L));
    assertThat(captured[0].sessionId()).isEqualTo(SESSION_ID);
    assertThat(captured[0].entryPoint()).isEqualTo(DefaultSingleRunService.RESUME_ENTRY_POINT);
    // 恢复必须走续跑链路，绝不能重新 process 一条新消息。
    verify(agentService, never()).process(any(), any());
    verify(agentService).resumeFromCheckpoint(session, RUN_ID, java.util.Set.of());
    // 原运行的快照链上要留下「已被谁接手」的记录，防同一任务被恢复两次。
    verify(checkpoints).markResumed(ORIGINAL_RUN_ID, RUN_ID);
  }

  @Test
  @DisplayName("普通「继续」走新任务路径：不查快照、不恢复，历史照常追加一条用户消息")
  void plainContinueNeverEntersResumePath() {
    when(profiles.get("agent"))
        .thenReturn(
            new Profile(
                "agent", null, null, null, List.of(), List.of(), List.of(), List.of(), List.of(),
                null));
    when(sessions.openOwned(any(), any(), any(), any(), any(), any())).thenReturn(session);
    when(coordinator.accept(any())).thenReturn(RUN_ID);
    when(coordinator.context(RUN_ID))
        .thenReturn(
            new com.sableos.core.run.RunContext(
                RUN_ID,
                null,
                SESSION_ID,
                SingleRunService.ENTRY_POINT,
                RunMode.NORMAL,
                NOW.plusSeconds(60),
                new CancellationToken(),
                (type, payload) -> null));
    when(agentService.process(session, "继续")).thenReturn("好，接着说");
    when(coordinator.find(RUN_ID)).thenReturn(Optional.of(completedRecord()));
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

    SingleRunOutput output =
        service.execute(
            new SingleRunRequest(
                "agent", "继续", SingleRunOutputFormat.JSON, Duration.ofSeconds(60), null, "alice"),
            new CancellationToken(),
            null);

    assertThat(output.status()).isEqualTo("COMPLETED");
    // 「继续」是一次普通新任务：绝不查快照、绝不走续跑链路。
    verify(planner, never()).plan(any());
    verify(agentService, never()).resumeFromCheckpoint(any(), any(), any());
    verify(agentService).process(session, "继续");
  }

  private static RunRecord originalRecord() {
    return new RunRecord(
        ORIGINAL_RUN_ID,
        SESSION_ID,
        null,
        "agent",
        "cli_run",
        RunMode.NORMAL,
        "local:alice",
        "trace-orig",
        RunStatus.FAILED,
        "INTERRUPTED",
        "进程重启",
        false,
        7L,
        NOW,
        NOW,
        NOW.plusSeconds(60),
        NOW.plusSeconds(5),
        NOW.plusSeconds(5));
  }

  private static RunRecord completedRecord() {
    return new RunRecord(
        RUN_ID,
        SESSION_ID,
        null,
        "agent",
        DefaultSingleRunService.RESUME_ENTRY_POINT,
        RunMode.NORMAL,
        "local:alice",
        "trace",
        RunStatus.COMPLETED,
        "COMPLETED",
        null,
        false,
        3L,
        NOW,
        NOW,
        NOW.plusMillis(12_500L),
        NOW.plusSeconds(1),
        NOW.plusSeconds(1));
  }
}
