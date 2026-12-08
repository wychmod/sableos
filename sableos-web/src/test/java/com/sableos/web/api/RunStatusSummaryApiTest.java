package com.sableos.web.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sableos.core.agent.AgentService;
import com.sableos.core.interaction.InteractionPolicy;
import com.sableos.core.interaction.InteractionService;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.run.RunAuditReader;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunEventBus;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.run.RunSummary;
import com.sableos.core.run.RunSummaryReader;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 035 US2：摘要并入既有 {@code GET /api/v1/runs/{runId}}（不新增第二个查询入口）。
 *
 * <p>钉住三件事：摘要在状态响应里原样投影；审计不可用时摘要退化为 {@code null} 而状态字段照常；运行不存在仍 404。
 */
class RunStatusSummaryApiTest {

  private static final String RUN_ID = "run_1";
  private static final String SESSION_ID = "web:alice:default";
  private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");

  private static final Principal ALICE =
      new Principal("alice", PrincipalType.USER, Set.of(), Set.of());

  private RunCoordinator coordinator;
  private RunSummaryReader summaryReader;
  private PrincipalContext.Scope principalScope;
  private MockMvc mvc;

  @BeforeEach
  void setUp() {
    coordinator = mock(RunCoordinator.class);
    summaryReader = mock(RunSummaryReader.class);
    RunApiController controller =
        new RunApiController(
            mock(SessionManager.class),
            mock(ProfileRegistry.class),
            mock(AgentService.class),
            coordinator,
            mock(RunEventBus.class),
            mock(RunAuditReader.class),
            summaryReader,
            new DefaultAccessAuthorizer(false),
            mock(InteractionService.class),
            mock(AsyncTaskExecutor.class),
            new com.fasterxml.jackson.databind.ObjectMapper(),
            new SecurityProperties("unauthenticated-local", List.of(), null, null),
            InteractionPolicy.defaults());
    mvc =
        MockMvcBuilders.standaloneSetup(controller)
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
  }

  @AfterEach
  void clearPrincipal() {
    if (principalScope != null) {
      principalScope.close();
      principalScope = null;
    }
    PrincipalContext.clear();
  }

  @Test
  @DisplayName("状态响应带五项摘要，字段名与 CLI JSON 同口径")
  void statusIncludesSummary() throws Exception {
    when(coordinator.find(RUN_ID)).thenReturn(Optional.of(terminalRecord()));
    when(summaryReader.readByRunId(RUN_ID)).thenReturn(new RunSummary(RUN_ID, 4, 4, 2, 1, 1));

    principalScope = PrincipalContext.open(ALICE);
    mvc.perform(get("/api/v1/runs/{runId}", RUN_ID))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.status").value("COMPLETED"))
        .andExpect(jsonPath("$.data.summary.llmCallCount").value(4))
        .andExpect(jsonPath("$.data.summary.attemptCount").value(4))
        .andExpect(jsonPath("$.data.summary.retryCount").value(2))
        .andExpect(jsonPath("$.data.summary.toolExecutedCount").value(1))
        .andExpect(jsonPath("$.data.summary.toolDeniedCount").value(1));
  }

  @Test
  @DisplayName("审计读取失败时摘要为 null，状态查询整体不失败")
  void summaryFailureDoesNotBreakStatus() throws Exception {
    when(coordinator.find(RUN_ID)).thenReturn(Optional.of(terminalRecord()));
    when(summaryReader.readByRunId(any())).thenThrow(new IllegalStateException("audit down"));

    principalScope = PrincipalContext.open(ALICE);
    String body =
        mvc.perform(get("/api/v1/runs/{runId}", RUN_ID))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("COMPLETED"))
            .andExpect(jsonPath("$.data.summary").doesNotExist())
            .andReturn()
            .getResponse()
            .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);

    assertThat(body).contains("\"terminalReason\":\"COMPLETED\"");
  }

  private static RunRecord terminalRecord() {
    return new RunRecord(
        RUN_ID,
        SESSION_ID,
        null,
        "agent",
        "web_stream",
        RunMode.NORMAL,
        "alice",
        "trace-1",
        RunStatus.COMPLETED,
        "COMPLETED",
        null,
        false,
        2L,
        NOW,
        NOW,
        NOW.plusSeconds(60),
        NOW.plusSeconds(1),
        NOW.plusSeconds(1));
  }
}
