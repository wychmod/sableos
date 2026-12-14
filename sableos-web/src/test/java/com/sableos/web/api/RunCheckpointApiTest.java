package com.sableos.web.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sableos.core.agent.AgentService;
import com.sableos.core.checkpoint.CheckpointKind;
import com.sableos.core.checkpoint.CheckpointPayload;
import com.sableos.core.checkpoint.CheckpointPayloadCodec;
import com.sableos.core.checkpoint.CheckpointStatus;
import com.sableos.core.checkpoint.ResumableRun;
import com.sableos.core.checkpoint.ResumeState;
import com.sableos.core.checkpoint.RunCheckpoint;
import com.sableos.core.checkpoint.RunCheckpointService;
import com.sableos.core.checkpoint.ToolActionOutcome;
import com.sableos.core.checkpoint.ToolActionSideEffect;
import com.sableos.core.checkpoint.ToolActionState;
import com.sableos.core.interaction.InteractionPolicy;
import com.sableos.core.interaction.InteractionService;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.run.RunAuditReader;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunEventBus;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.security.DefaultAccessAuthorizer;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalContext;
import com.sableos.core.security.PrincipalType;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.web.GlobalExceptionHandler;
import com.sableos.web.security.SecurityProperties;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 057：两个只读端点的鉴权、投影与「没有快照就是 404」。 */
class RunCheckpointApiTest {

  private static final String RUN_ID = "run_057";
  private static final String SESSION_ID = "web:alice:default";
  private static final Instant NOW = Instant.parse("2026-12-13T00:00:00Z");
  private static final Principal ALICE =
      new Principal("alice", PrincipalType.USER, Set.of(), Set.of());

  private RunCoordinator coordinator;
  private RunCheckpointService checkpointService;
  private SessionManager sessionManager;
  private PrincipalContext.Scope principalScope;
  private MockMvc mvc;

  @BeforeEach
  void setUp() {
    coordinator = mock(RunCoordinator.class);
    checkpointService = mock(RunCheckpointService.class);
    sessionManager = mock(SessionManager.class);
    RunApiController controller =
        new RunApiController(
            sessionManager,
            mock(ProfileRegistry.class),
            mock(AgentService.class),
            coordinator,
            mock(RunEventBus.class),
            mock(RunAuditReader.class),
            null,
            new DefaultAccessAuthorizer(false),
            mock(InteractionService.class),
            mock(AsyncTaskExecutor.class),
            new com.fasterxml.jackson.databind.ObjectMapper(),
            new SecurityProperties("unauthenticated-local", List.of(), null, null),
            InteractionPolicy.defaults(),
            null,
            checkpointService);
    mvc =
        MockMvcBuilders.standaloneSetup(controller)
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
  }

  @AfterEach
  void clear() {
    if (principalScope != null) {
      principalScope.close();
      principalScope = null;
    }
    PrincipalContext.clear();
  }

  @Test
  @DisplayName("最新快照投影出进度、待核对项与剩余预算，且不含 payload 原文")
  void latestCheckpointProjectsPayload() throws Exception {
    when(coordinator.find(RUN_ID)).thenReturn(Optional.of(record()));
    CheckpointPayload payload =
        new CheckpointPayload(
            CheckpointPayload.CURRENT_SCHEMA_VERSION,
            new CheckpointPayload.OriginalTask(12, "abc", "读文件，改文件"),
            3,
            2,
            "[]",
            false,
            List.of(new CheckpointPayload.TodoSnapshot("改文件", "in_progress", "正在改")),
            List.of(new CheckpointPayload.PendingToolCall("call-2", "run_shell", "cmd=pytest")),
            List.of(new CheckpointPayload.ConfirmedResult("call-1", "write_file", true, "已写入")),
            List.of(
                new ToolActionState(
                    "call-1",
                    "write_file",
                    ToolActionSideEffect.FILE_WRITE,
                    ToolActionOutcome.CONFIRMED),
                new ToolActionState(
                    "call-2", "run_shell", ToolActionSideEffect.SHELL, ToolActionOutcome.UNKNOWN)),
            12_500L,
            "ws-1",
            null,
            false);
    when(checkpointService.latest(RUN_ID))
        .thenReturn(
            Optional.of(
                new RunCheckpoint(
                    "ckp-1",
                    RUN_ID,
                    SESSION_ID,
                    3L,
                    CheckpointKind.PRE_TOOL,
                    CheckpointStatus.RUNNING,
                    null,
                    CheckpointPayloadCodec.encode(payload),
                    NOW)));

    principalScope = PrincipalContext.open(ALICE);
    String body =
        mvc.perform(get("/api/v1/runs/{runId}/checkpoints/latest", RUN_ID))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.runId").value(RUN_ID))
            .andExpect(jsonPath("$.data.version").value(3))
            .andExpect(jsonPath("$.data.status").value("RUNNING"))
            .andExpect(jsonPath("$.data.resumable").value("UNKNOWN"))
            .andExpect(jsonPath("$.data.remainingActiveBudgetMs").value(12500))
            .andExpect(jsonPath("$.data.messagesTruncated").value(false))
            .andExpect(jsonPath("$.data.todos[0].content").value("改文件"))
            .andExpect(jsonPath("$.data.confirmedResults[0].toolCallId").value("call-1"))
            .andExpect(jsonPath("$.data.toolActions[1].outcome").value("UNKNOWN"))
            .andExpect(jsonPath("$.data.pendingVerification").isArray())
            .andReturn()
            .getResponse()
            .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);

    // 回传的是投影，不是 payload_json 原文——脱敏责任不能推给前端。
    assertThat(body).doesNotContain("payloadJson").doesNotContain("messagesJson");
  }

  @Test
  @DisplayName("没有快照的运行返回 404，不编造空记录")
  void missingCheckpointIsNotFound() throws Exception {
    when(coordinator.find(RUN_ID)).thenReturn(Optional.of(record()));
    when(checkpointService.latest(RUN_ID)).thenReturn(Optional.empty());

    principalScope = PrincipalContext.open(ALICE);
    mvc.perform(get("/api/v1/runs/{runId}/checkpoints/latest", RUN_ID))
        .andExpect(status().isNotFound());
  }

  @Test
  @DisplayName("运行不存在返回 404（与状态查询同口径）")
  void unknownRunIsNotFound() throws Exception {
    when(coordinator.find(RUN_ID)).thenReturn(Optional.empty());

    principalScope = PrincipalContext.open(ALICE);
    mvc.perform(get("/api/v1/runs/{runId}/checkpoints/latest", RUN_ID))
        .andExpect(status().isNotFound());
  }

  @Test
  @DisplayName("未认证返回 401")
  void unauthenticatedIsUnauthorized() throws Exception {
    PrincipalContext.clear();
    mvc.perform(get("/api/v1/runs/{runId}/checkpoints/latest", RUN_ID))
        .andExpect(status().isUnauthorized());
  }

  @Test
  @DisplayName("按会话列出可恢复运行，包含已收尾但与可恢复状态的区分")
  void resumableRunsListed() throws Exception {
    Session session = new Session(SESSION_ID, "default", "web", "alice");
    when(sessionManager.get(SESSION_ID)).thenReturn(Optional.of(session));
    when(checkpointService.listResumable(SESSION_ID))
        .thenReturn(
            List.of(
                new ResumableRun(
                    RUN_ID,
                    SESSION_ID,
                    "default",
                    4L,
                    CheckpointKind.PRE_TOOL,
                    ResumeState.UNKNOWN,
                    "读文件，改文件",
                    1,
                    NOW,
                    "FAILED"),
                new ResumableRun(
                    "run_done",
                    SESSION_ID,
                    "default",
                    9L,
                    CheckpointKind.TERMINAL,
                    ResumeState.NOT_RESUMABLE,
                    "已完成的任务",
                    0,
                    NOW,
                    "COMPLETED")));

    principalScope = PrincipalContext.open(ALICE);
    mvc.perform(get("/api/v1/sessions/{sessionId}/resumable-runs", SESSION_ID))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.length()").value(2))
        .andExpect(jsonPath("$.data[0].runId").value(RUN_ID))
        .andExpect(jsonPath("$.data[0].resumable").value("UNKNOWN"))
        .andExpect(jsonPath("$.data[0].pendingVerificationCount").value(1))
        .andExpect(jsonPath("$.data[1].resumable").value("NOT_RESUMABLE"));
  }

  @Test
  @DisplayName("会话不存在返回 404")
  void unknownSessionIsNotFound() throws Exception {
    when(sessionManager.get(SESSION_ID)).thenReturn(Optional.empty());

    principalScope = PrincipalContext.open(ALICE);
    mvc.perform(get("/api/v1/sessions/{sessionId}/resumable-runs", SESSION_ID))
        .andExpect(status().isNotFound());
  }

  @Test
  @DisplayName("未装配快照服务时列表退化为空表而不是 500")
  void listWithoutServiceIsEmpty() throws Exception {
    Session session = new Session(SESSION_ID, "default", "web", "alice");
    when(sessionManager.get(SESSION_ID)).thenReturn(Optional.of(session));
    RunApiController controller =
        new RunApiController(
            sessionManager,
            mock(ProfileRegistry.class),
            mock(AgentService.class),
            coordinator,
            mock(RunEventBus.class),
            mock(RunAuditReader.class),
            null,
            new DefaultAccessAuthorizer(false),
            mock(InteractionService.class),
            mock(AsyncTaskExecutor.class),
            new com.fasterxml.jackson.databind.ObjectMapper(),
            new SecurityProperties("unauthenticated-local", List.of(), null, null),
            InteractionPolicy.defaults(),
            null,
            null);
    MockMvc withoutService =
        MockMvcBuilders.standaloneSetup(controller)
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

    principalScope = PrincipalContext.open(ALICE);
    withoutService
        .perform(get("/api/v1/sessions/{sessionId}/resumable-runs", SESSION_ID))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.length()").value(0));
    withoutService
        .perform(get("/api/v1/runs/{runId}/checkpoints/latest", RUN_ID))
        .andExpect(status().isNotFound());
  }

  private static RunRecord record() {
    return new RunRecord(
        RUN_ID,
        SESSION_ID,
        null,
        "default",
        "cli_resume",
        RunMode.NORMAL,
        "alice",
        "trace-1",
        RunStatus.FAILED,
        "INTERRUPTED",
        "进程重启",
        false,
        3L,
        NOW,
        NOW,
        NOW.plusSeconds(60),
        NOW.plusSeconds(2),
        NOW.plusSeconds(2));
  }
}
