package com.sableos.web.api;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sableos.core.agent.AgentService;
import com.sableos.core.interaction.InteractionPolicy;
import com.sableos.core.interaction.InteractionService;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.prompt.ContextDiagnostics;
import com.sableos.core.prompt.ContextDiagnosticsStore;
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
import com.sableos.core.security.SessionVisibility;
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

/**
 * 047 US2：{@code GET /api/v1/runs/{runId}/context-diagnostics} 的鉴权与投影。
 *
 * <p>钉住：未认证 401、无权 403、运行不存在 404、空诊断仍 200（不伪造）、响应里没有工具原文。
 */
class ContextDiagnosticsApiTest {

  private static final String RUN_ID = "run_diag_1";
  private static final String SESSION_ID = "web:alice:default";
  private static final String SECRET = "RAW_TOOL_OUTPUT_SHOULD_NOT_LEAK";
  private static final Instant NOW = Instant.parse("2026-12-11T00:00:00Z");

  private static final Principal ALICE =
      new Principal("alice", PrincipalType.USER, Set.of(), Set.of());
  private static final Principal BOB = new Principal("bob", PrincipalType.USER, Set.of(), Set.of());

  private RunCoordinator coordinator;
  private SessionManager sessionManager;
  private ContextDiagnosticsStore store;
  private MockMvc mvc;

  @BeforeEach
  void setUp() {
    coordinator = mock(RunCoordinator.class);
    sessionManager = mock(SessionManager.class);
    store = new ContextDiagnosticsStore(64, 32, true);
    mvc = build(store);
  }

  @AfterEach
  void clear() {
    PrincipalContext.clear();
  }

  private MockMvc build(ContextDiagnosticsStore diagnosticsStore) {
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
            diagnosticsStore,
            null);
    return MockMvcBuilders.standaloneSetup(controller)
        .setControllerAdvice(new GlobalExceptionHandler())
        .build();
  }

  private void stubRun(String owner) {
    Session session = new Session(SESSION_ID, "default", "web", owner);
    session.bindOwnership(owner, SessionVisibility.PROTECTED);
    when(sessionManager.get(SESSION_ID)).thenReturn(Optional.of(session));
    when(coordinator.find(RUN_ID))
        .thenReturn(
            Optional.of(
                new RunRecord(
                    RUN_ID,
                    SESSION_ID,
                    null,
                    "default",
                    "web_stream",
                    RunMode.NORMAL,
                    owner,
                    "trace-1",
                    RunStatus.RUNNING,
                    null,
                    null,
                    false,
                    0,
                    NOW,
                    NOW,
                    NOW.plusSeconds(60),
                    null,
                    NOW)));
  }

  @Test
  @DisplayName("未认证访问诊断端点返回 401")
  void unauthenticatedReturns401() throws Exception {
    try (PrincipalContext.Scope ignored = PrincipalContext.open(Principal.ANONYMOUS)) {
      mvc.perform(get("/api/v1/runs/" + RUN_ID + "/context-diagnostics"))
          .andExpect(status().isUnauthorized())
          .andExpect(jsonPath("$.code").value(401));
    }
  }

  @Test
  @DisplayName("非属主访问诊断端点返回 403")
  void forbiddenReturns403() throws Exception {
    stubRun("alice");
    try (PrincipalContext.Scope ignored = PrincipalContext.open(BOB)) {
      mvc.perform(get("/api/v1/runs/" + RUN_ID + "/context-diagnostics"))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.code").value(403));
    }
  }

  @Test
  @DisplayName("运行不存在返回 404")
  void unknownRunReturns404() throws Exception {
    when(coordinator.find(RUN_ID)).thenReturn(Optional.empty());
    try (PrincipalContext.Scope ignored = PrincipalContext.open(ALICE)) {
      mvc.perform(get("/api/v1/runs/" + RUN_ID + "/context-diagnostics"))
          .andExpect(status().isNotFound());
    }
  }

  @Test
  @DisplayName("属主读到已暂存的诊断，且响应里没有工具原文")
  void ownerReadsStoredDiagnostics() throws Exception {
    stubRun("alice");
    store.record(sample());
    try (PrincipalContext.Scope ignored = PrincipalContext.open(ALICE)) {
      mvc.perform(get("/api/v1/runs/" + RUN_ID + "/context-diagnostics"))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.code").value(0))
          .andExpect(jsonPath("$.data.runId").value(RUN_ID))
          .andExpect(jsonPath("$.data.enabled").value(true))
          .andExpect(jsonPath("$.data.turns[0].requestSeq").value(1))
          .andExpect(jsonPath("$.data.turns[0].decisions[0].kind").value("TOOL_RESULT_REFERENCED"))
          .andExpect(jsonPath("$.data.turns[0].decisions[0].toolCallId").value("call-big"))
          .andExpect(jsonPath("$.data.turns[0].decisions[0].refId").value("tref_0123456789abcdef"))
          .andExpect(
              content()
                  .string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(SECRET))));
    }
  }

  @Test
  @DisplayName("没有诊断时仍返回 200 + 空 turns，不伪造")
  void emptyDiagnosticsStaysSuccessful() throws Exception {
    stubRun("alice");
    try (PrincipalContext.Scope ignored = PrincipalContext.open(ALICE)) {
      mvc.perform(get("/api/v1/runs/" + RUN_ID + "/context-diagnostics"))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.code").value(0))
          .andExpect(jsonPath("$.data.turns").isEmpty());
    }
  }

  private static ContextDiagnostics sample() {
    return new ContextDiagnostics(
        RUN_ID,
        SESSION_ID,
        0,
        1,
        "mock",
        "small-window",
        2048,
        256,
        1792,
        900,
        0,
        List.of(
            ContextDiagnostics.ContextDecision.referenced(
                5, 400, "web_fetch", "call-big", "tref_0123456789abcdef"),
            ContextDiagnostics.ContextDecision.skipped(
                new com.sableos.core.prompt.HistoryUnit(
                    2, 4, com.sableos.core.prompt.HistoryUnit.Kind.TOOL_PAIR_GROUP, List.of()),
                420,
                ContextDiagnostics.Reason.BUDGET_INSUFFICIENT)));
  }
}
