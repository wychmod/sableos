package com.sableos.web.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.agent.AgentService;
import com.sableos.core.checkpoint.CheckpointKind;
import com.sableos.core.checkpoint.CheckpointPayload;
import com.sableos.core.checkpoint.CheckpointPayloadCodec;
import com.sableos.core.checkpoint.CheckpointStatus;
import com.sableos.core.checkpoint.ResumePreflight;
import com.sableos.core.checkpoint.RunCheckpoint;
import com.sableos.core.checkpoint.RunCheckpointService;
import com.sableos.core.checkpoint.ToolActionOutcome;
import com.sableos.core.checkpoint.ToolActionSideEffect;
import com.sableos.core.checkpoint.ToolActionState;
import com.sableos.core.checkpoint.verify.ResumeReasonCodes;
import com.sableos.core.checkpoint.verify.ResumeVerdict;
import com.sableos.core.checkpoint.verify.ResumeVerifier;
import com.sableos.core.checkpoint.verify.VerifierCheck;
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
import com.sableos.core.session.SessionManager;
import com.sableos.web.GlobalExceptionHandler;
import com.sableos.web.security.SecurityProperties;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 058：{@code GET /api/v1/runs/{runId}/resume-verification} 的鉴权、结论投影与只读性。 */
class ResumeVerificationApiTest {

  private static final String RUN_ID = "run_058";
  private static final String SESSION_ID = "web:alice:default";
  private static final Instant NOW = Instant.parse("2026-12-13T00:00:00Z");
  private static final Principal ALICE =
      new Principal("alice", PrincipalType.USER, Set.of(), Set.of());

  private RunCoordinator coordinator;
  private RunCheckpointService checkpointService;
  private SessionManager sessionManager;
  private PrincipalContext.Scope principalScope;
  private final AtomicInteger verifications = new AtomicInteger();

  @BeforeEach
  void setUp() {
    coordinator = mock(RunCoordinator.class);
    checkpointService = mock(RunCheckpointService.class);
    sessionManager = mock(SessionManager.class);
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
  @DisplayName("通过时投影逐项明细与缺结果调用，且不回传载荷原文")
  void passProjectsChecks() throws Exception {
    ResumeVerdict.Pass pass =
        new ResumeVerdict.Pass(
            List.of(new VerifierCheck("快照完整性", VerifierCheck.Status.PASS, null)),
            0,
            List.of(),
            Set.of("call-r1"));

    mvc(context -> pass)
        .perform(get("/api/v1/runs/{runId}/resume-verification", RUN_ID))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.data.passed").value(true))
        .andExpect(jsonPath("$.data.runId").value(RUN_ID))
        .andExpect(jsonPath("$.data.resumable").value("UNKNOWN"))
        .andExpect(jsonPath("$.data.checks[0].name").value("快照完整性"))
        .andExpect(jsonPath("$.data.checks[0].status").value("PASS"))
        .andExpect(jsonPath("$.data.unconfirmedToolCalls[0]").value("call-r1"))
        .andExpect(jsonPath("$.data.reasonCode").doesNotExist())
        .andExpect(jsonPath("$.data.messagesJson").doesNotExist());
  }

  @Test
  @DisplayName("拦截时给出原因码、影响范围与核对方法，HTTP 仍是 200（结论不是错误）")
  void blockedProjectsReason() throws Exception {
    mvc(context ->
            new ResumeVerdict.Blocked(
                ResumeReasonCodes.AMBIGUOUS_NOTIFY,
                "通知已发出但回执丢失",
                "可能已送达",
                "去目标渠道核对",
                List.of(
                    new VerifierCheck(
                        "工具动作与结果",
                        VerifierCheck.Status.BLOCKED,
                        ResumeReasonCodes.AMBIGUOUS_NOTIFY)),
                1))
        .perform(get("/api/v1/runs/{runId}/resume-verification", RUN_ID))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.passed").value(false))
        .andExpect(jsonPath("$.data.reasonCode").value(ResumeReasonCodes.AMBIGUOUS_NOTIFY))
        .andExpect(jsonPath("$.data.impactScope").value("可能已送达"))
        .andExpect(jsonPath("$.data.remediation").value("去目标渠道核对"))
        .andExpect(jsonPath("$.data.pendingVerificationCount").value(1))
        .andExpect(jsonPath("$.data.checks[0].status").value("BLOCKED"));
  }

  @Test
  @DisplayName("重复调用只读：核对器每次都拿到同一份现场，端点不写任何东西")
  void readOnlyAndRepeatable() throws Exception {
    MockMvc mvc = mvc(context -> new ResumeVerdict.Pass(List.of(), 0, List.of(), Set.of()));

    mvc.perform(get("/api/v1/runs/{runId}/resume-verification", RUN_ID)).andExpect(status().isOk());
    mvc.perform(get("/api/v1/runs/{runId}/resume-verification", RUN_ID)).andExpect(status().isOk());

    assertThat(verifications.get()).isEqualTo(2);
  }

  @Test
  @DisplayName("未装核对器时如实回报「未启用核对」，不伪装通过")
  void missingVerifierIsReported() throws Exception {
    mvc(null)
        .perform(get("/api/v1/runs/{runId}/resume-verification", RUN_ID))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.passed").value(false))
        .andExpect(jsonPath("$.data.reasonCode").value(ResumeReasonCodes.RESUME_UNAVAILABLE));
  }

  @Test
  @DisplayName("核对器抛异常时 fail-closed，不把 500 抛给调用方")
  void verifierFailureIsFailClosed() throws Exception {
    mvc(context -> {
          throw new IllegalStateException("boom");
        })
        .perform(get("/api/v1/runs/{runId}/resume-verification", RUN_ID))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.passed").value(false))
        .andExpect(jsonPath("$.data.reasonCode").value(ResumeReasonCodes.VERIFIER_ERROR));
  }

  @Test
  @DisplayName("运行不存在 404、未认证 401、非属主 403")
  void accessControl() throws Exception {
    when(coordinator.find("run_missing")).thenReturn(Optional.empty());
    when(coordinator.find(RUN_ID)).thenReturn(Optional.of(record()));
    MockMvc mvc = mvc(context -> new ResumeVerdict.Pass(List.of(), 0, List.of(), Set.of()));

    principalScope = PrincipalContext.open(ALICE);
    mvc.perform(get("/api/v1/runs/{runId}/resume-verification", "run_missing"))
        .andExpect(status().isNotFound());

    // 别的操作员不能借只读核对端点看到他人运行的现场结论。
    PrincipalContext.clear();
    principalScope =
        PrincipalContext.open(new Principal("bob", PrincipalType.USER, Set.of(), Set.of()));
    mvc.perform(get("/api/v1/runs/{runId}/resume-verification", RUN_ID))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value(403));

    PrincipalContext.clear();
    mvc.perform(get("/api/v1/runs/{runId}/resume-verification", RUN_ID))
        .andExpect(status().isUnauthorized());
  }

  // ---------------------------------------------------------------- 夹具

  /** 用「核对器结论 → 057 的 Decision」的翻译壳装配；control == null 表示本部署没装恢复校验。 */
  private MockMvc mvc(ResumeVerifier verifier) {
    when(coordinator.find(RUN_ID)).thenReturn(Optional.of(record()));
    CheckpointPayload payload =
        new CheckpointPayload(
            CheckpointPayload.CURRENT_SCHEMA_VERSION,
            null,
            2,
            1,
            "[]",
            false,
            List.of(),
            List.of(),
            List.of(),
            List.of(
                new ToolActionState(
                    "call-r1", "read_file", ToolActionSideEffect.NONE, ToolActionOutcome.UNKNOWN)),
            30_000L,
            null,
            null,
            false,
            null);
    RunCheckpoint latest =
        new RunCheckpoint(
            "ckp-1",
            RUN_ID,
            SESSION_ID,
            2L,
            CheckpointKind.PRE_TOOL,
            CheckpointStatus.RUNNING,
            null,
            CheckpointPayloadCodec.encode(payload),
            NOW);
    when(checkpointService.latest(RUN_ID)).thenReturn(Optional.of(latest));
    when(checkpointService.pendingVerification(RUN_ID)).thenReturn(List.of());
    ResumePreflight preflight =
        verifier == null
            ? null
            : new com.sableos.core.checkpoint.VerifyingResumePreflight(
                context -> {
                  verifications.incrementAndGet();
                  return verifier.verify(context);
                });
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
            new ObjectMapper(),
            new SecurityProperties("unauthenticated-local", List.of(), null, null),
            InteractionPolicy.defaults(),
            null,
            checkpointService,
            preflight);
    MockMvc built =
        MockMvcBuilders.standaloneSetup(controller)
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    principalScope = PrincipalContext.open(ALICE);
    return built;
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
        0L,
        NOW,
        NOW,
        NOW.plusSeconds(60),
        NOW,
        NOW);
  }
}
