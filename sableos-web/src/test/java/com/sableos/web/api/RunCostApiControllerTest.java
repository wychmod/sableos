package com.sableos.web.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sableos.core.cost.RunCostGap;
import com.sableos.core.cost.RunCostLine;
import com.sableos.core.cost.RunCostReason;
import com.sableos.core.cost.RunCostReport;
import com.sableos.core.cost.RunCostService;
import com.sableos.core.cost.RunCostTotal;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.DefaultAccessAuthorizer;
import com.sableos.core.security.ForbiddenException;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalContext;
import com.sableos.core.security.PrincipalType;
import com.sableos.web.GlobalExceptionHandler;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 055：{@code GET /api/v1/runs/{runId}/cost} 的授权与投影。
 *
 * <p>金额对外是字符串（plain 十进制）：JSON 数字在部分客户端按 double 解析，会把精确复算的末位吃掉。
 */
class RunCostApiControllerTest {

  private static final String RUN_ID = "run_1";
  private static final Instant NOW = Instant.parse("2026-12-13T00:00:00Z");
  private static final Principal ALICE =
      new Principal("alice", PrincipalType.USER, Set.of(), Set.of());

  private RunCoordinator coordinator;
  private RunCostService costService;
  private PrincipalContext.Scope principalScope;
  private MockMvc mvc;

  @BeforeEach
  void setUp() {
    coordinator = mock(RunCoordinator.class);
    costService = mock(RunCostService.class);
    mvc = mvcWith(new DefaultAccessAuthorizer(false));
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
  @DisplayName("正常报告：金额为字符串、带范围与版本、五字段信封")
  void returnsProjectedReport() throws Exception {
    when(coordinator.find(RUN_ID)).thenReturn(Optional.of(record()));
    when(costService.readByRunId(RUN_ID)).thenReturn(report());

    principalScope = PrincipalContext.open(ALICE);
    mvc.perform(get("/api/v1/runs/{runId}/cost", RUN_ID))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.data.totals[0].currency").value("CNY"))
        .andExpect(jsonPath("$.data.totals[0].amount").value("0.002100"))
        .andExpect(jsonPath("$.data.complete").value(true))
        .andExpect(jsonPath("$.data.currencyMerged").value(false))
        .andExpect(jsonPath("$.data.pricingVersions[0]").value("v1"))
        .andExpect(jsonPath("$.data.lines[0].inputTokens").value(800))
        .andExpect(
            jsonPath("$.data.scope").value(org.hamcrest.Matchers.containsString("llm_calls")));
  }

  @Test
  @DisplayName("运行不存在：404")
  void unknownRunIsNotFound() throws Exception {
    when(coordinator.find(RUN_ID)).thenReturn(Optional.empty());

    principalScope = PrincipalContext.open(ALICE);
    mvc.perform(get("/api/v1/runs/{runId}/cost", RUN_ID)).andExpect(status().isNotFound());
  }

  @Test
  @DisplayName("无权：403（授权复用 018，不新写鉴权）")
  void forbiddenIsRejected() throws Exception {
    MockMvc strict =
        MockMvcBuilders.standaloneSetup(
                new RunCostApiController(costService, coordinator, deniedAuthorizer()))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

    when(coordinator.find(RUN_ID)).thenReturn(Optional.of(record()));

    principalScope = PrincipalContext.open(ALICE);
    strict.perform(get("/api/v1/runs/{runId}/cost", RUN_ID)).andExpect(status().isForbidden());
  }

  @Test
  @DisplayName("未装配费用服务：404 而不是伪造 0 元报告")
  void missingServiceIsNotFound() throws Exception {
    MockMvc noService =
        MockMvcBuilders.standaloneSetup(
                new RunCostApiController(null, coordinator, new DefaultAccessAuthorizer(false)))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

    when(coordinator.find(RUN_ID)).thenReturn(Optional.of(record()));

    principalScope = PrincipalContext.open(ALICE);
    noService.perform(get("/api/v1/runs/{runId}/cost", RUN_ID)).andExpect(status().isNotFound());
  }

  @Test
  @DisplayName("缺口被投影为 cause 明细（不把缺失当免费）")
  void gapsAreProjected() throws Exception {
    RunCostReport withGap =
        new RunCostReport(
            RUN_ID,
            List.of(),
            List.of(),
            List.of(
                new RunCostGap(
                    "openai", "ghost", null, null, RunCostReason.PRICE_NOT_CONFIGURED, 2)),
            List.of(),
            "scope",
            List.of("assumption"),
            false,
            false,
            0);
    when(coordinator.find(RUN_ID)).thenReturn(Optional.of(record()));
    when(costService.readByRunId(RUN_ID)).thenReturn(withGap);

    principalScope = PrincipalContext.open(ALICE);
    String body =
        mvc.perform(get("/api/v1/runs/{runId}/cost", RUN_ID))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.complete").value(false))
            .andExpect(jsonPath("$.data.gaps[0].reason").value("PRICE_NOT_CONFIGURED"))
            .andExpect(jsonPath("$.data.gaps[0].callCount").value(2))
            .andReturn()
            .getResponse()
            .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);

    assertThat(body).contains("\"totals\":[]");
  }

  private MockMvc mvcWith(AccessAuthorizer authorizer) {
    return MockMvcBuilders.standaloneSetup(
            new RunCostApiController(costService, coordinator, authorizer))
        .setControllerAdvice(new GlobalExceptionHandler())
        .build();
  }

  /** 除「运行对象级授权」外全部委托真实现：只让 requireRunAccess 抛 403，精确钉住本端点的越权路径。 */
  private static AccessAuthorizer deniedAuthorizer() {
    DefaultAccessAuthorizer delegate = new DefaultAccessAuthorizer(false);
    return new AccessAuthorizer() {
      @Override
      public Principal requireAuthenticated(Principal principal) {
        return delegate.requireAuthenticated(principal);
      }

      @Override
      public void requireSessionAccess(
          Principal principal,
          com.sableos.core.session.Session session,
          com.sableos.core.security.SessionAction action) {
        delegate.requireSessionAccess(principal, session, action);
      }

      @Override
      public boolean canViewSession(Principal principal, com.sableos.core.session.Session session) {
        return delegate.canViewSession(principal, session);
      }

      @Override
      public void requireRunAccess(
          Principal principal, RunRecord run, com.sableos.core.security.RunAction action) {
        throw new ForbiddenException("Access denied");
      }
    };
  }

  private static RunCostReport report() {
    return new RunCostReport(
        RUN_ID,
        List.of(new RunCostTotal("CNY", new BigDecimal("0.002100"), 1, 1)),
        List.of(
            new RunCostLine(
                "openai",
                "gpt-x",
                "CNY",
                "v1",
                1,
                800L,
                200L,
                0L,
                100L,
                new BigDecimal("0.002100"))),
        List.of(),
        List.of("v1"),
        "估算基于已落库的 llm_calls 用量与配置单价（计价版本 v1），不含未记录的调用",
        List.of("缓存用量与输入用量均按上游原值计价，未做任何按零退化"),
        false,
        false,
        0);
  }

  private static RunRecord record() {
    return new RunRecord(
        RUN_ID,
        "web:alice:default",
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
