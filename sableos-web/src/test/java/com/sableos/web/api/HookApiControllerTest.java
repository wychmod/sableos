package com.sableos.web.api;

import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sableos.core.hook.HookActionType;
import com.sableos.core.hook.HookDecision;
import com.sableos.core.hook.HookEngineProperties;
import com.sableos.core.hook.HookExecutionAuditor;
import com.sableos.core.hook.HookExecutionMode;
import com.sableos.core.hook.HookExecutionRecord;
import com.sableos.core.hook.HookExecutionStatus;
import com.sableos.core.hook.HookPoint;
import com.sableos.core.hook.HookRule;
import com.sableos.core.hook.HookRuleStore;
import com.sableos.core.hook.HookScope;
import com.sableos.core.hook.LifecycleHookEngine;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.security.DefaultAccessAuthorizer;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalContext;
import com.sableos.core.security.PrincipalType;
import com.sableos.web.GlobalExceptionHandler;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 029：Hook 管理 6 端点的鉴权、五字段信封、CRUD、400 / 404 / 409、reload 与字段脱敏。 */
class HookApiControllerTest {

  private static final Instant NOW = Instant.parse("2026-12-03T04:00:00Z");
  private static final Principal ADMIN =
      new Principal("admin-1", PrincipalType.ADMIN, Set.of("ADMIN"), Set.of());
  private static final Principal USER =
      new Principal("user-1", PrincipalType.USER, Set.of(), Set.of());
  private static final Principal OTHER_USER =
      new Principal("user-2", PrincipalType.USER, Set.of(), Set.of());

  private static final String VALID_BODY =
      "{\"name\":\"post-run-ops-alert\",\"hookPoint\":\"RUN_END\","
          + "\"actionType\":\"NOTIFY_CHANNEL\",\"allowExternalSideEffect\":true,"
          + "\"actionConfig\":{\"channelName\":\"ops-alerts\"}}";

  private HookRuleStore ruleStore;
  private HookExecutionAuditor executionAuditor;
  private LifecycleHookEngine hookEngine;
  private RunCoordinator runCoordinator;
  private MockMvc mvc;

  @BeforeEach
  void setUp() {
    ruleStore = mock(HookRuleStore.class);
    executionAuditor = mock(HookExecutionAuditor.class);
    hookEngine = mock(LifecycleHookEngine.class);
    runCoordinator = mock(RunCoordinator.class);
    mvc =
        MockMvcBuilders.standaloneSetup(
                new HookApiController(
                    ruleStore,
                    executionAuditor,
                    hookEngine,
                    new DefaultAccessAuthorizer(false),
                    runCoordinator,
                    HookEngineProperties.defaults()))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
  }

  @Test
  @DisplayName("列表返回五字段信封与规则视图")
  void listEnvelope() throws Exception {
    when(ruleStore.listAll()).thenReturn(List.of(rule()));

    performAs(ADMIN, get("/api/v1/hooks"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.message").value("ok"))
        .andExpect(jsonPath("$.timestamp").exists())
        .andExpect(jsonPath("$.traceId").hasJsonPath())
        .andExpect(jsonPath("$.data[0].id").value("hk_1"))
        .andExpect(jsonPath("$.data[0].hookPoint").value("RUN_END"))
        .andExpect(jsonPath("$.data[0].scope.profileNames[0]").value("daily-report"))
        .andExpect(jsonPath("$.data[0].actionConfig.channelName").value("ops-alerts"));
  }

  @Test
  @DisplayName("创建补默认值、落库并刷新引擎")
  void createPersistsAndReloads() throws Exception {
    when(ruleStore.findByName("post-run-ops-alert")).thenReturn(Optional.empty());
    when(ruleStore.countEnabledByHookPoint(HookPoint.RUN_END)).thenReturn(0L);
    when(ruleStore.save(any(HookRule.class))).thenAnswer(invocation -> invocation.getArgument(0));

    performAs(
            ADMIN,
            post("/api/v1/hooks").contentType(MediaType.APPLICATION_JSON).content(VALID_BODY))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.data.id").value(startsWith("hk_")))
        .andExpect(jsonPath("$.data.priority").value(100))
        .andExpect(jsonPath("$.data.enabled").value(true))
        .andExpect(jsonPath("$.data.timeoutMs").value(3000))
        .andExpect(jsonPath("$.data.createdBy").value("admin-1"))
        .andExpect(jsonPath("$.data.updatedBy").value("admin-1"));

    ArgumentCaptor<HookRule> saved = ArgumentCaptor.forClass(HookRule.class);
    verify(ruleStore).save(saved.capture());
    org.junit.jupiter.api.Assertions.assertEquals("admin-1", saved.getValue().createdBy());
    org.junit.jupiter.api.Assertions.assertEquals(
        HookActionType.NOTIFY_CHANNEL, saved.getValue().actionType());
    verify(hookEngine).reloadRules();
  }

  @Test
  @DisplayName("更新保留 id / createdBy / createdAt 并刷新引擎")
  void updatePreservesIdentityAndReloads() throws Exception {
    when(ruleStore.findById("hk_1")).thenReturn(Optional.of(rule()));
    when(ruleStore.findByName("post-run-ops-alert")).thenReturn(Optional.of(rule()));
    when(ruleStore.save(any(HookRule.class))).thenAnswer(invocation -> invocation.getArgument(0));

    performAs(
            ADMIN,
            put("/api/v1/hooks/hk_1").contentType(MediaType.APPLICATION_JSON).content(VALID_BODY))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.id").value("hk_1"))
        .andExpect(jsonPath("$.data.createdBy").value("creator"))
        .andExpect(jsonPath("$.data.updatedBy").value("admin-1"))
        .andExpect(jsonPath("$.data.createdAt").value(NOW.toString()));

    verify(hookEngine).reloadRules();
  }

  @Test
  @DisplayName("删除成功返回 data=null 并刷新引擎")
  void deleteReloads() throws Exception {
    when(ruleStore.deleteById("hk_1")).thenReturn(true);

    performAs(ADMIN, delete("/api/v1/hooks/hk_1"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.data").value(nullValue()));

    verify(hookEngine).reloadRules();
  }

  @Test
  @DisplayName("删除不存在返回 404 且不刷新引擎")
  void deleteMissing404() throws Exception {
    when(ruleStore.deleteById("missing")).thenReturn(false);

    performAs(ADMIN, delete("/api/v1/hooks/missing")).andExpect(status().isNotFound());

    verify(hookEngine, never()).reloadRules();
  }

  @Test
  @DisplayName("详情不存在返回 404")
  void getMissing404() throws Exception {
    when(ruleStore.findById("missing")).thenReturn(Optional.empty());

    performAs(ADMIN, get("/api/v1/hooks/missing")).andExpect(status().isNotFound());
  }

  @Test
  @DisplayName("未认证 401、非管理员 403")
  void authGates() throws Exception {
    performAs(Principal.ANONYMOUS, get("/api/v1/hooks")).andExpect(status().isUnauthorized());
    performAs(USER, get("/api/v1/hooks")).andExpect(status().isForbidden());
  }

  @Test
  @DisplayName("非法 name 返回 400")
  void invalidName400() throws Exception {
    performAs(
            ADMIN,
            post("/api/v1/hooks")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"name\":\"bad name\",\"hookPoint\":\"RUN_END\",\"actionType\":\"AUDIT_LOG\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(400));
  }

  @Test
  @DisplayName("动作与节点组合非法返回 400")
  void invalidCombination400() throws Exception {
    performAs(
            ADMIN,
            post("/api/v1/hooks")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"name\":\"x\",\"hookPoint\":\"PRE_TOOL\",\"actionType\":\"NOTIFY_CHANNEL\","
                        + "\"allowExternalSideEffect\":true,\"actionConfig\":{\"channelName\":\"ops\"}}"))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName("外发型通知必须显式确认 allowExternalSideEffect")
  void notifyRequiresSideEffect400() throws Exception {
    performAs(
            ADMIN,
            post("/api/v1/hooks")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"name\":\"x\",\"hookPoint\":\"POST_TOOL\",\"actionType\":\"NOTIFY_CHANNEL\","
                        + "\"actionConfig\":{\"channelName\":\"ops\"}}"))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName("RUN_END 的 scope.toolNames 必须为空")
  void runEndTools400() throws Exception {
    performAs(
            ADMIN,
            post("/api/v1/hooks")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"name\":\"x\",\"hookPoint\":\"RUN_END\",\"actionType\":\"AUDIT_LOG\","
                        + "\"scope\":{\"profileNames\":[],\"toolNames\":[\"notify\"]}}"))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName("优先级与超时超出上限返回 400")
  void priorityAndTimeoutBounds400() throws Exception {
    performAs(
            ADMIN,
            post("/api/v1/hooks")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"name\":\"x\",\"hookPoint\":\"PRE_TOOL\",\"actionType\":\"AUDIT_LOG\","
                        + "\"priority\":10001}"))
        .andExpect(status().isBadRequest());

    performAs(
            ADMIN,
            post("/api/v1/hooks")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"name\":\"x\",\"hookPoint\":\"PRE_TOOL\",\"actionType\":\"AUDIT_LOG\","
                        + "\"timeoutMs\":50}"))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName("敏感字段名与非法正则返回 400")
  void sensitiveFieldAndRegex400() throws Exception {
    performAs(
            ADMIN,
            post("/api/v1/hooks")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"name\":\"x\",\"hookPoint\":\"PRE_TOOL\",\"actionType\":\"RULE_VALIDATE\","
                        + "\"allowedInputFields\":[\"auth_token\"],"
                        + "\"actionConfig\":{\"requiredFields\":[\"auth_token\"]}}"))
        .andExpect(status().isBadRequest());

    performAs(
            ADMIN,
            post("/api/v1/hooks")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"name\":\"x\",\"hookPoint\":\"PRE_TOOL\",\"actionType\":\"RULE_VALIDATE\","
                        + "\"allowedInputFields\":[\"command\"],"
                        + "\"actionConfig\":{\"argumentRegexDeny\":{\"command\":\"(unclosed\"}}}"))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName("RULE_VALIDATE 引用未声明字段与未知 config 键返回 400")
  void referenceAndUnknownConfig400() throws Exception {
    performAs(
            ADMIN,
            post("/api/v1/hooks")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"name\":\"x\",\"hookPoint\":\"PRE_TOOL\",\"actionType\":\"RULE_VALIDATE\","
                        + "\"allowedInputFields\":[\"path\"],"
                        + "\"actionConfig\":{\"fieldDenylist\":{\"channel\":[\"prod\"]}}}"))
        .andExpect(status().isBadRequest());

    performAs(
            ADMIN,
            post("/api/v1/hooks")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"name\":\"x\",\"hookPoint\":\"RUN_END\",\"actionType\":\"NOTIFY_CHANNEL\","
                        + "\"allowExternalSideEffect\":true,"
                        + "\"actionConfig\":{\"channelName\":\"ops\",\"token\":\"secret\"}}"))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName("同名冲突 409")
  void duplicateName409() throws Exception {
    when(ruleStore.findByName("post-run-ops-alert"))
        .thenReturn(Optional.of(rule("hk_2", "post-run-ops-alert")));

    performAs(
            ADMIN,
            post("/api/v1/hooks").contentType(MediaType.APPLICATION_JSON).content(VALID_BODY))
        .andExpect(status().isConflict());
  }

  @Test
  @DisplayName("启用规则数达上限返回 400")
  void maxEnabledRules400() throws Exception {
    when(ruleStore.findByName("post-run-ops-alert")).thenReturn(Optional.empty());
    when(ruleStore.countEnabledByHookPoint(HookPoint.RUN_END)).thenReturn(32L);

    performAs(
            ADMIN,
            post("/api/v1/hooks").contentType(MediaType.APPLICATION_JSON).content(VALID_BODY))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName("规则响应不输出 config 秘密键，并净化 CRLF")
  void responseWhitelistsConfigAndSanitizes() throws Exception {
    when(ruleStore.findById("hk_1")).thenReturn(Optional.of(rule()));

    performAs(ADMIN, get("/api/v1/hooks/hk_1"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.description").value("line1_line2"))
        .andExpect(jsonPath("$.data.actionConfig.channelName").value("ops-alerts"))
        .andExpect(jsonPath("$.data.actionConfig.token").doesNotExist());
  }

  @Test
  @DisplayName("运行审计返回五字段信封、按状态过滤并净化摘要")
  void runHooksEnvelopeAndFilters() throws Exception {
    when(runCoordinator.find("run_1")).thenReturn(Optional.of(run("user-1")));
    when(executionAuditor.findByRunId("run_1"))
        .thenReturn(
            List.of(
                audit(101L, HookExecutionStatus.SUCCEEDED),
                audit(102L, HookExecutionStatus.TIMEOUT)));

    performAs(ADMIN, get("/api/v1/runs/run_1/hooks?status=TIMEOUT"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.message").value("ok"))
        .andExpect(jsonPath("$.timestamp").exists())
        .andExpect(jsonPath("$.traceId").hasJsonPath())
        .andExpect(jsonPath("$.data.length()").value(1))
        .andExpect(jsonPath("$.data[0].id").value(102))
        .andExpect(jsonPath("$.data[0].status").value("TIMEOUT"))
        .andExpect(jsonPath("$.data[0].reason").value("line1_line2"));
  }

  @Test
  @DisplayName("运行审计摘要按字段输出且净化 CRLF")
  void runHooksSanitizesSummary() throws Exception {
    when(runCoordinator.find("run_1")).thenReturn(Optional.of(run("user-1")));
    when(executionAuditor.findByRunId("run_1"))
        .thenReturn(List.of(audit(101L, HookExecutionStatus.SUCCEEDED)));

    performAs(ADMIN, get("/api/v1/runs/run_1/hooks"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data[0].inputSummary.toolSuccess").value(true))
        .andExpect(jsonPath("$.data[0].inputSummary.resultSummary").value("lineA_lineB"));
  }

  @Test
  @DisplayName("运行不存在 404、非属主 403")
  void runHooksNotFoundAndForbidden() throws Exception {
    when(runCoordinator.find("missing")).thenReturn(Optional.empty());
    performAs(ADMIN, get("/api/v1/runs/missing/hooks")).andExpect(status().isNotFound());

    when(runCoordinator.find("run_1")).thenReturn(Optional.of(run("user-1")));
    performAs(OTHER_USER, get("/api/v1/runs/run_1/hooks")).andExpect(status().isForbidden());
  }

  @Test
  @DisplayName("运行审计未认证 401")
  void runHooksUnauthenticated401() throws Exception {
    performAs(Principal.ANONYMOUS, get("/api/v1/runs/run_1/hooks"))
        .andExpect(status().isUnauthorized());
    verify(runCoordinator, never()).find(anyString());
  }

  private ResultActions performAs(Principal principal, MockHttpServletRequestBuilder request)
      throws Exception {
    try (PrincipalContext.Scope ignored = PrincipalContext.open(principal)) {
      return mvc.perform(request);
    }
  }

  private static HookRule rule() {
    return rule("hk_1", "post-run-ops-alert");
  }

  private static HookRule rule(String id, String name) {
    return new HookRule(
        id,
        name,
        "line1\nline2",
        HookPoint.RUN_END,
        50,
        true,
        new HookScope(List.of("daily-report"), List.of()),
        List.of(),
        HookActionType.NOTIFY_CHANNEL,
        Map.of(
            "channelName",
            "ops-alerts",
            "onlyOnFailure",
            true,
            "titlePrefix",
            "[SableOS]",
            "token",
            "secret-value"),
        true,
        3000,
        "creator",
        "creator",
        NOW,
        NOW);
  }

  private static HookExecutionRecord audit(long id, HookExecutionStatus status) {
    return new HookExecutionRecord(
        id,
        "hk_1",
        "post-run-ops-alert",
        HookPoint.POST_TOOL,
        HookActionType.NOTIFY_CHANNEL,
        "evt_1",
        "run_1",
        "web:user-1:daily-report",
        "call_1",
        "notify",
        "daily-report",
        RunMode.NORMAL,
        1,
        HookDecision.ALLOW,
        status,
        HookExecutionMode.REAL,
        "line1\nline2",
        "{\"toolSuccess\":true,\"resultSummary\":\"lineA\\nlineB\"}",
        2L,
        "trace-1",
        NOW,
        NOW);
  }

  private static RunRecord run(String owner) {
    return new RunRecord(
        "run_1",
        "web:user-1:daily-report",
        null,
        "daily-report",
        "web",
        RunMode.NORMAL,
        owner,
        "trace-1",
        RunStatus.COMPLETED,
        null,
        null,
        false,
        1L,
        NOW,
        NOW,
        NOW,
        NOW,
        NOW);
  }
}
