package com.sableos.web.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.sableos.core.diagnostics.AgentDiagnosticsReport;
import com.sableos.core.diagnostics.AgentDiagnosticsService;
import com.sableos.core.diagnostics.DefinitionState;
import com.sableos.core.diagnostics.DependencyStatus;
import com.sableos.core.diagnostics.DiagnosticsSnapshotConflictException;
import com.sableos.core.diagnostics.McpView;
import com.sableos.core.diagnostics.ProfileView;
import com.sableos.core.diagnostics.ProviderConfigState;
import com.sableos.core.diagnostics.ProviderView;
import com.sableos.core.diagnostics.SkillState;
import com.sableos.core.diagnostics.SkillView;
import com.sableos.core.diagnostics.ToolState;
import com.sableos.core.diagnostics.ToolView;
import com.sableos.core.mcp.CredentialStatus;
import com.sableos.core.mcp.McpServerSource;
import com.sableos.core.mcp.McpTransportType;
import com.sableos.core.provider.ModelCapability;
import com.sableos.core.security.ForbiddenException;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalContext;
import com.sableos.core.security.PrincipalType;
import com.sableos.core.security.UnauthenticatedException;
import com.sableos.web.GlobalExceptionHandler;
import com.sableos.web.NoStoreCacheInterceptor;
import jakarta.servlet.Filter;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 031：诊断端点的五字段信封、鉴权边界、no-store 与 409 映射。 */
class AgentDiagnosticsApiControllerTest {

  private static final Principal ADMIN =
      new Principal("admin-1", PrincipalType.ADMIN, Set.of("ADMIN"), Set.of());
  private static final String DIAGNOSTICS_PATH = "/api/v1/agents/daily-a/diagnostics";

  private AgentDiagnosticsService service;

  @BeforeEach
  void setUp() {
    service = mock(AgentDiagnosticsService.class);
  }

  @Test
  @DisplayName("成功响应是五字段信封且禁止缓存")
  void returnsFiveFieldEnvelopeAndNoStore() throws Exception {
    when(service.inspect(eq(ADMIN), eq("daily-a"))).thenReturn(Optional.of(sampleReport()));

    mvc(ADMIN)
        .perform(get(DIAGNOSTICS_PATH))
        .andExpect(status().isOk())
        .andExpect(header().string(NoStoreCacheInterceptor.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.message").value("ok"))
        .andExpect(jsonPath("$.data").isMap())
        .andExpect(jsonPath("$.timestamp").isString())
        .andExpect(jsonPath("$.traceId").hasJsonPath())
        .andExpect(jsonPath("$.data.agentName").value("daily-a"))
        .andExpect(jsonPath("$.data.observedAt").value("2026-12-03T01:00:00Z"))
        .andExpect(jsonPath("$.data.profile.definitionState").value("MATCHES_REGISTERED"))
        .andExpect(jsonPath("$.data.profile.bodyAvailable").value(true))
        .andExpect(jsonPath("$.data.provider.configState").value("EFFECTIVE"))
        .andExpect(jsonPath("$.data.provider.credentialStatus").value("NOT_REQUIRED"))
        .andExpect(jsonPath("$.data.provider.dependencyStatus").value("UNCHECKED"))
        .andExpect(jsonPath("$.data.tools[0].state").value("EAGER"))
        .andExpect(jsonPath("$.data.tools[0].ownerServer").value("metrics"))
        .andExpect(jsonPath("$.data.skills[0].issueCode").value(nullValue()))
        .andExpect(jsonPath("$.data.mcpServers[0].status").value("AVAILABLE"))
        .andExpect(jsonPath("$.data.mcpServers[0].loadedToolCount").value(2))
        .andExpect(jsonPath("$.data.mcpServers[0].stale").value(false));
  }

  @Test
  @DisplayName("非法 Agent 名 → 400，message 点名原因且禁止缓存")
  void rejectsInvalidNameWith400() throws Exception {
    when(service.inspect(any(), eq("bad!name")))
        .thenThrow(new IllegalArgumentException("非法的 Agent 名"));

    mvc(ADMIN)
        .perform(get("/api/v1/agents/bad!name/diagnostics"))
        .andExpect(status().isBadRequest())
        .andExpect(header().string(NoStoreCacheInterceptor.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.code").value(400))
        .andExpect(jsonPath("$.message").value("非法的 Agent 名"))
        .andExpect(jsonPath("$.data").value(nullValue()));
  }

  @Test
  @DisplayName("匿名调用 → 401 固定话术")
  void rejectsAnonymousWith401() throws Exception {
    when(service.inspect(any(), any()))
        .thenThrow(new UnauthenticatedException("Authentication required"));

    mvc(Principal.ANONYMOUS)
        .perform(get(DIAGNOSTICS_PATH))
        .andExpect(status().isUnauthorized())
        .andExpect(header().string(NoStoreCacheInterceptor.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.code").value(401))
        .andExpect(jsonPath("$.message").value("Authentication required"));
  }

  @Test
  @DisplayName("无权访问：目标存在与不存在返回同一固定 403 文案")
  void forbiddenMessageIsSameForExistingAndMissingTargets() throws Exception {
    when(service.inspect(any(), any())).thenThrow(new ForbiddenException("目标存在细节不应外泄"));

    MvcResult existing = mvc(ADMIN).perform(get(DIAGNOSTICS_PATH)).andReturn();
    MvcResult hidden =
        mvc(ADMIN).perform(get("/api/v1/agents/hidden-agent/diagnostics")).andReturn();

    assertThat(existing.getResponse().getStatus()).isEqualTo(403);
    assertThat(hidden.getResponse().getStatus()).isEqualTo(403);
    assertThat(existing.getResponse().getHeader(NoStoreCacheInterceptor.CACHE_CONTROL))
        .isEqualTo("no-store");
    assertThat(hidden.getResponse().getHeader(NoStoreCacheInterceptor.CACHE_CONTROL))
        .isEqualTo("no-store");
    assertThat(existing.getResponse().getContentAsString())
        .contains("\"message\":\"Access denied\"");
    assertThat(hidden.getResponse().getContentAsString()).contains("\"message\":\"Access denied\"");
  }

  @Test
  @DisplayName("授权通过但未登记 → 404")
  void returns404WhenAuthorizedButUnregistered() throws Exception {
    when(service.inspect(eq(ADMIN), eq("ghost"))).thenReturn(Optional.empty());

    mvc(ADMIN)
        .perform(get("/api/v1/agents/ghost/diagnostics"))
        .andExpect(status().isNotFound())
        .andExpect(header().string(NoStoreCacheInterceptor.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.code").value(404))
        .andExpect(jsonPath("$.message").value("Agent 不存在: ghost"));
  }

  @Test
  @DisplayName("Profile 反复换代 → 409")
  void returns409OnSnapshotConflict() throws Exception {
    when(service.inspect(any(), any()))
        .thenThrow(new DiagnosticsSnapshotConflictException("Agent 配置在读取期间持续变化，请重试"));

    mvc(ADMIN)
        .perform(get(DIAGNOSTICS_PATH))
        .andExpect(status().isConflict())
        .andExpect(header().string(NoStoreCacheInterceptor.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.code").value(409))
        .andExpect(jsonPath("$.message").value("Agent 配置在读取期间持续变化，请重试"));
  }

  @Test
  @DisplayName("报告直接投影：空问题码与空摘要按 null 输出")
  void projectsNullableFieldsAsNull() throws Exception {
    when(service.inspect(eq(ADMIN), eq("daily-a"))).thenReturn(Optional.of(sampleReport()));

    mvc(ADMIN)
        .perform(get(DIAGNOSTICS_PATH))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.skills[0].summary").value(nullValue()))
        .andExpect(jsonPath("$.data.mcpServers[0].issueCode").value(nullValue()))
        .andExpect(jsonPath("$.data.mcpServers[0].lastCheckedAt").value(notNullValue()));
  }

  private MockMvc mvc(Principal principal) {
    return MockMvcBuilders.standaloneSetup(new AgentDiagnosticsApiController(service))
        .setControllerAdvice(new GlobalExceptionHandler())
        .addInterceptors(new NoStoreCacheInterceptor())
        .addFilters(principalFilter(principal))
        .setMessageConverters(new MappingJackson2HttpMessageConverter(bootObjectMapper()))
        .build();
  }

  /** 复刻 Spring Boot 的 Java Time 口径：Instant 序列化为 ISO-8601 字符串而不是 epoch 数字。 */
  private static ObjectMapper bootObjectMapper() {
    ObjectMapper mapper = new ObjectMapper();
    mapper.registerModule(new JavaTimeModule());
    mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    return mapper;
  }

  private static Filter principalFilter(Principal principal) {
    return (request, response, chain) -> {
      try (PrincipalContext.Scope ignored = PrincipalContext.open(principal)) {
        chain.doFilter(request, response);
      }
    };
  }

  private static AgentDiagnosticsReport sampleReport() {
    return new AgentDiagnosticsReport(
        "daily-a",
        Instant.parse("2026-12-03T01:00:00Z"),
        new ProfileView(
            "daily-a",
            "workspace:agents/daily-a/AGENT.md",
            DefinitionState.MATCHES_REGISTERED,
            "workspace:agents/daily-a/AGENT.md#body",
            Boolean.TRUE,
            10,
            20),
        new ProviderView(
            "fixture",
            "report-model",
            "mock",
            ProviderConfigState.EFFECTIVE,
            CredentialStatus.NOT_REQUIRED,
            DependencyStatus.UNCHECKED,
            ModelCapability.CapabilitySource.CONSERVATIVE_FALLBACK),
        List.of(new ToolView("list_metrics", ToolState.EAGER, "metrics")),
        List.of(
            new SkillView(
                "report-format",
                "workspace:agents/daily-a/skills/report-format",
                SkillState.EFFECTIVE,
                null,
                null)),
        List.of(
            new McpView(
                "metrics",
                McpTransportType.STDIO,
                McpServerSource.YAML_FILE,
                DependencyStatus.AVAILABLE,
                CredentialStatus.NOT_REQUIRED,
                2,
                Instant.parse("2026-12-03T00:59:01Z"),
                1L,
                Boolean.FALSE,
                null,
                null)));
  }
}
