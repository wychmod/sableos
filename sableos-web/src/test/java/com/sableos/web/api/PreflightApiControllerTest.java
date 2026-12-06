package com.sableos.web.api;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.sableos.core.preflight.PreflightConfigSource;
import com.sableos.core.preflight.PreflightConfigView;
import com.sableos.core.preflight.PreflightReport;
import com.sableos.core.preflight.PreflightServiceImpl;
import com.sableos.core.preflight.PreflightTargetNotFoundException;
import com.sableos.core.preflight.SourceStatus;
import com.sableos.core.preflight.SourceView;
import com.sableos.core.preflight.TestDeliveryResult;
import com.sableos.core.preflight.TestDeliveryStatus;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunNotFoundException;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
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
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 030：试跑入口的请求体白名单、202 / Location、报告查询与 401 / 403 / 404 语义。 */
class PreflightApiControllerTest {

  private static final Principal ADMIN =
      new Principal("admin-1", PrincipalType.ADMIN, Set.of("ADMIN"), Set.of());
  private static final Instant NOW = Instant.parse("2026-12-06T03:00:00Z");
  private static final String PROFILE = "weather-daily";
  private static final String RUN_ID = "run_preflight_1";
  private static final String START_PATH = "/api/v1/agents/" + PROFILE + "/preflights";
  private static final String REPORT_PATH = START_PATH + "/" + RUN_ID;

  private PreflightServiceImpl service;

  @BeforeEach
  void setUp() {
    service = mock(PreflightServiceImpl.class);
  }

  @Test
  @DisplayName("受理成功：202 + Location 指向报告 + 五字段信封展示配置版本")
  void startReturns202WithLocationAndConfigVersion() throws Exception {
    when(service.startDetailed(eq(ADMIN), eq(PROFILE), eq("请执行天气任务")))
        .thenReturn(new PreflightServiceImpl.StartedRun(run(RunStatus.ACCEPTED), "cfg_1234abcd"));

    mvc(ADMIN)
        .perform(
            post(START_PATH)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"message\":\"请执行天气任务\"}"))
        .andExpect(status().isAccepted())
        .andExpect(header().string("Location", START_PATH + "/" + RUN_ID))
        .andExpect(header().string(NoStoreCacheInterceptor.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.message").value("ok"))
        .andExpect(jsonPath("$.data.runId").value(RUN_ID))
        .andExpect(jsonPath("$.data.sessionId").value("preflight:admin-1:" + PROFILE + ":1"))
        .andExpect(jsonPath("$.data.mode").value("PREFLIGHT"))
        .andExpect(jsonPath("$.data.status").value("ACCEPTED"))
        .andExpect(jsonPath("$.data.configVersion").value("cfg_1234abcd"))
        .andExpect(jsonPath("$.data.deadlineAt").value("2026-12-06T03:01:00Z"));
  }

  @Test
  @DisplayName("请求体只接受 message：会话 / 模式 / 草稿 / 接收器字段一律 400 且不触达服务")
  void rejectsAnyFieldOtherThanMessage() throws Exception {
    for (String field :
        List.of(
            "sessionId",
            "mode",
            "runId",
            "draft",
            "receiver",
            "testTarget",
            "profile",
            "entryPoint")) {
      mvc(ADMIN)
          .perform(
              post(START_PATH)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"message\":\"x\",\"" + field + "\":\"y\"}"))
          .andExpect(status().isBadRequest())
          .andExpect(header().string(NoStoreCacheInterceptor.CACHE_CONTROL, "no-store"))
          .andExpect(jsonPath("$.code").value(400))
          .andExpect(jsonPath("$.message").value("不支持的试跑参数：" + field))
          .andExpect(jsonPath("$.data").value(nullValue()));
    }
    verifyNoInteractions(service);
  }

  @Test
  @DisplayName("非法请求体：非 JSON、非对象、缺 message、message 非文本均为 400")
  void rejectsMalformedBodies() throws Exception {
    String[] bodies = {"not-json", "[1,2]", "{}", "{\"message\":42}", "{\"message\":null}", ""};
    for (String body : bodies) {
      mvc(ADMIN)
          .perform(post(START_PATH).contentType(MediaType.APPLICATION_JSON).content(body))
          .andExpect(status().isBadRequest())
          .andExpect(header().string(NoStoreCacheInterceptor.CACHE_CONTROL, "no-store"))
          .andExpect(jsonPath("$.code").value(400));
    }
    verifyNoInteractions(service);
  }

  @Test
  @DisplayName("报告查询：200 + 按 runId 的正文、来源、计划渠道与投递结论")
  void getReturnsReport() throws Exception {
    when(service.get(eq(ADMIN), eq(PROFILE), eq(RUN_ID))).thenReturn(report());

    mvc(ADMIN)
        .perform(get(REPORT_PATH))
        .andExpect(status().isOk())
        .andExpect(header().string(NoStoreCacheInterceptor.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.data.runId").value(RUN_ID))
        .andExpect(jsonPath("$.data.mode").value("PREFLIGHT"))
        .andExpect(jsonPath("$.data.config.version").value("cfg_1234abcd"))
        .andExpect(jsonPath("$.data.config.source").value("REGISTERED"))
        .andExpect(jsonPath("$.data.previewText").value("北京 4°C，建议穿保暖外套。"))
        .andExpect(jsonPath("$.data.previewTruncated").value(false))
        .andExpect(jsonPath("$.data.sources[0].source").value("测试天气源"))
        .andExpect(jsonPath("$.data.sources[0].status").value("READ"))
        .andExpect(jsonPath("$.data.plannedChannels[0].channel").value("lesson31-weather"))
        .andExpect(jsonPath("$.data.testDelivery.status").value("DELIVERED"))
        .andExpect(jsonPath("$.data.testDelivery.targetAlias").value("weather-test"))
        .andExpect(jsonPath("$.data.toolSteps[0].toolName").value("notify"))
        .andExpect(jsonPath("$.data.status").value("COMPLETED"));
    verify(service).get(ADMIN, PROFILE, RUN_ID);
  }

  @Test
  @DisplayName("匿名 → 401；无管理权 → 403；目标或运行不存在 → 404，均禁止缓存")
  void mapsAuthorizationAndExistenceFailures() throws Exception {
    doThrow(new UnauthenticatedException("Authentication required"))
        .when(service)
        .startDetailed(any(), any(), any());
    mvc(Principal.ANONYMOUS)
        .perform(
            post(START_PATH).contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"x\"}"))
        .andExpect(status().isUnauthorized())
        .andExpect(header().string(NoStoreCacheInterceptor.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.message").value("Authentication required"));

    doThrow(new ForbiddenException("仅管理员可试跑")).when(service).startDetailed(any(), any(), any());
    mvc(ADMIN)
        .perform(
            post(START_PATH).contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"x\"}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.message").value("Access denied"));

    doThrow(new PreflightTargetNotFoundException(PROFILE)).when(service).get(any(), any(), any());
    mvc(ADMIN)
        .perform(get(REPORT_PATH))
        .andExpect(status().isNotFound())
        .andExpect(header().string(NoStoreCacheInterceptor.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.message").value("试跑目标不存在"));

    doThrow(new RunNotFoundException(RUN_ID)).when(service).get(any(), any(), any());
    mvc(ADMIN)
        .perform(get(REPORT_PATH))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value(404));
  }

  @Test
  @DisplayName("Location 片段按 URL 安全字符归一：非白名单字符替换为下划线")
  void locationIsUrlSafe() throws Exception {
    String name = "weather~daily";
    when(service.startDetailed(any(), eq(name), any()))
        .thenReturn(new PreflightServiceImpl.StartedRun(run(RunStatus.ACCEPTED), "cfg_1"));

    mvc(ADMIN)
        .perform(
            post("/api/v1/agents/weather~daily/preflights")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"message\":\"x\"}"))
        .andExpect(status().isAccepted())
        .andExpect(
            header().string("Location", "/api/v1/agents/weather_daily/preflights/" + RUN_ID));
  }

  private MockMvc mvc(Principal principal) {
    return MockMvcBuilders.standaloneSetup(new PreflightApiController(service))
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

  private static RunRecord run(RunStatus status) {
    return new RunRecord(
        RUN_ID,
        "preflight:admin-1:" + PROFILE + ":1",
        null,
        PROFILE,
        "web_preflight",
        RunMode.PREFLIGHT,
        "admin-1",
        "trace-1",
        status,
        null,
        null,
        false,
        0L,
        NOW,
        NOW,
        NOW.plusSeconds(60),
        null,
        NOW.plusSeconds(1));
  }

  private static PreflightReport report() {
    return new PreflightReport(
        RUN_ID,
        "preflight:admin-1:" + PROFILE + ":1",
        "trace-1",
        PROFILE,
        RunMode.PREFLIGHT,
        new PreflightConfigView(PreflightConfigSource.REGISTERED, "cfg_1234abcd", NOW),
        RunStatus.COMPLETED,
        null,
        false,
        "北京 4°C，建议穿保暖外套。",
        false,
        List.of(new SourceView("read_1", "测试天气源", SourceStatus.READ)),
        List.of(
            new com.sableos.core.preflight.PlannedChannelView(
                "notify_1", "lesson31-weather", "webhook")),
        new TestDeliveryResult(TestDeliveryStatus.DELIVERED, "notify_1", "weather-test", null),
        List.of(
            new com.sableos.core.preflight.ToolStepView(
                "notify_1",
                "notify",
                com.sableos.core.tool.ToolExecutionMode.REAL,
                true,
                "测试接收器已确认")),
        List.of(),
        false,
        NOW.plusSeconds(2));
  }
}
