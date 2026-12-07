package com.sableos.web.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.sableos.core.provider.Usage;
import com.sableos.core.run.RunAuditReader;
import com.sableos.core.run.SessionAuditReader;
import com.sableos.core.run.SessionAuditReader.AuditPage;
import com.sableos.core.run.SessionAuditReader.AuditQuery;
import com.sableos.core.run.SessionAuditReader.AuditSlice;
import com.sableos.core.run.SessionAuditReader.AuditUsage;
import com.sableos.core.security.DefaultAccessAuthorizer;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalContext;
import com.sableos.core.security.PrincipalType;
import com.sableos.core.security.SessionVisibility;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.web.GlobalExceptionHandler;
import com.sableos.web.api.dto.TraceAuditView;
import com.sableos.web.common.ApiResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 审计查询 P1：两端口径（游标下推、用量三态、401/403/404、traceId CRLF 不污染日志）。 */
class AuditQueryApiControllerTest {

  private static final String SESSION_A = "web:alice:default";
  private static final String SESSION_B = "web:bob:default";
  private static final String TRACE = "4bf92f3577b34da6a3ce929d0e0e4736";
  private static final Instant NOW = Instant.parse("2026-12-07T10:00:00Z");

  private static final Principal ALICE =
      new Principal("alice", PrincipalType.USER, Set.of(), Set.of());
  private static final Principal BOB = new Principal("bob", PrincipalType.USER, Set.of(), Set.of());

  private SessionManager sessionManager;
  private SessionAuditReader auditReader;
  private AuditQueryApiController controller;
  private MockMvc mvc;

  @BeforeEach
  void setUp() {
    sessionManager = mock(SessionManager.class);
    auditReader = mock(SessionAuditReader.class);
    controller =
        new AuditQueryApiController(
            sessionManager, new DefaultAccessAuthorizer(false), auditReader);
    mvc =
        MockMvcBuilders.standaloneSetup(controller)
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
  }

  @AfterEach
  void clearPrincipal() {
    PrincipalContext.clear();
  }

  private static Session protectedSession(String id, String owner) {
    Session session = new Session(id, "default", "web", owner);
    session.bindOwnership(owner, SessionVisibility.PROTECTED);
    return session;
  }

  @Test
  @DisplayName("按会话查询：200 + 5 字段信封 + 两个切片 + 用量汇总")
  void bySessionReturnsSlicesAndUsage() throws Exception {
    when(sessionManager.get(SESSION_A))
        .thenReturn(Optional.of(protectedSession(SESSION_A, "alice")));
    when(auditReader.readBySessionId(eq(SESSION_A), any(), any())).thenReturn(page());

    try (PrincipalContext.Scope ignored = PrincipalContext.open(ALICE)) {
      // 用量直接取读取器对「本页返回记录」的汇总：缓存已含在 prompt/total 内，不重复相加。
      mvc.perform(get("/api/v1/sessions/" + SESSION_A + "/audit"))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.code").value(0))
          .andExpect(jsonPath("$.message").value("ok"))
          .andExpect(jsonPath("$.timestamp").exists())
          .andExpect(jsonPath("$.traceId").value(org.hamcrest.Matchers.nullValue()))
          .andExpect(jsonPath("$.data.sessionId").value(SESSION_A))
          .andExpect(jsonPath("$.data.llmCalls.items.length()").value(2))
          .andExpect(jsonPath("$.data.llmCalls.items[0].id").value(2))
          .andExpect(jsonPath("$.data.llmCalls.items[0].promptTokens").value(10))
          .andExpect(jsonPath("$.data.llmCalls.hasMore").value(true))
          .andExpect(jsonPath("$.data.llmCalls.nextCursor").value(2))
          .andExpect(jsonPath("$.data.toolInvocations.items[0].id").value(5))
          .andExpect(jsonPath("$.data.toolInvocations.items[0].toolName").value("http_get"))
          .andExpect(jsonPath("$.data.toolInvocations.hasMore").value(false))
          .andExpect(jsonPath("$.data.toolInvocations.nextCursor").value((Object) null))
          .andExpect(jsonPath("$.data.usage.promptTokens").value(11))
          .andExpect(jsonPath("$.data.usage.completionTokens").value(22))
          .andExpect(jsonPath("$.data.usage.totalTokens").value(33))
          .andExpect(jsonPath("$.data.usage.cacheReadTokens").value(0))
          .andExpect(jsonPath("$.data.usage.cacheWriteTokens").value(0))
          .andExpect(jsonPath("$.data.usage.llmCallCount").value(2));
    }
  }

  @Test
  @DisplayName("分页参数原样下推：limit 与 before 进入 AuditQuery")
  void paginationParametersReachReader() throws Exception {
    when(sessionManager.get(SESSION_A))
        .thenReturn(Optional.of(protectedSession(SESSION_A, "alice")));
    when(auditReader.readBySessionId(any(), any(), any())).thenReturn(page());

    try (PrincipalContext.Scope ignored = PrincipalContext.open(ALICE)) {
      mvc.perform(
              get("/api/v1/sessions/" + SESSION_A + "/audit")
                  .param("llmLimit", "7")
                  .param("llmBefore", "99")
                  .param("toolLimit", "9")
                  .param("toolBefore", "42"))
          .andExpect(status().isOk());
    }

    org.mockito.ArgumentCaptor<AuditQuery> llmCaptor =
        org.mockito.ArgumentCaptor.forClass(AuditQuery.class);
    org.mockito.ArgumentCaptor<AuditQuery> toolCaptor =
        org.mockito.ArgumentCaptor.forClass(AuditQuery.class);
    verify(auditReader).readBySessionId(eq(SESSION_A), llmCaptor.capture(), toolCaptor.capture());
    assertThat(llmCaptor.getValue()).isEqualTo(new AuditQuery(7, 99L));
    assertThat(toolCaptor.getValue()).isEqualTo(new AuditQuery(9, 42L));
  }

  @Test
  @DisplayName("limit 越界返回 400 且不查审计")
  void limitOutOfRangeReturns400() throws Exception {
    when(sessionManager.get(SESSION_A))
        .thenReturn(Optional.of(protectedSession(SESSION_A, "alice")));

    try (PrincipalContext.Scope ignored = PrincipalContext.open(ALICE)) {
      mvc.perform(get("/api/v1/sessions/" + SESSION_A + "/audit").param("llmLimit", "0"))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value(400));

      mvc.perform(get("/api/v1/sessions/" + SESSION_A + "/audit").param("toolLimit", "201"))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value(400));
    }
    verify(auditReader, never()).readBySessionId(anyString(), any(), any());
  }

  @Test
  @DisplayName("按会话查询：未认证 401，不查审计")
  void bySessionUnauthenticatedReturns401() throws Exception {
    try (PrincipalContext.Scope ignored = PrincipalContext.open(Principal.ANONYMOUS)) {
      mvc.perform(get("/api/v1/sessions/" + SESSION_A + "/audit"))
          .andExpect(status().isUnauthorized())
          .andExpect(jsonPath("$.code").value(401));
    }
    verify(auditReader, never()).readBySessionId(anyString(), any(), any());
  }

  @Test
  @DisplayName("按会话查询：非属主 403，零审计泄露")
  void bySessionForbiddenReturns403() throws Exception {
    when(sessionManager.get(SESSION_A))
        .thenReturn(Optional.of(protectedSession(SESSION_A, "alice")));

    try (PrincipalContext.Scope ignored = PrincipalContext.open(BOB)) {
      mvc.perform(get("/api/v1/sessions/" + SESSION_A + "/audit"))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.code").value(403));
    }
    verify(auditReader, never()).readBySessionId(anyString(), any(), any());
  }

  @Test
  @DisplayName("按会话查询：会话不存在 404")
  void bySessionMissingReturns404() throws Exception {
    when(sessionManager.get(SESSION_A)).thenReturn(Optional.empty());

    try (PrincipalContext.Scope ignored = PrincipalContext.open(ALICE)) {
      mvc.perform(get("/api/v1/sessions/" + SESSION_A + "/audit"))
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.code").value(404));
    }
  }

  @Test
  @DisplayName("按 traceId：过滤掉不可判定归属与不可见的记录，用量只统计可见项")
  void byTraceFiltersInvisibleSessions() throws Exception {
    when(sessionManager.get(SESSION_A))
        .thenReturn(Optional.of(protectedSession(SESSION_A, "alice")));
    when(sessionManager.get(SESSION_B)).thenReturn(Optional.of(protectedSession(SESSION_B, "bob")));
    when(sessionManager.get("web:ghost:default")).thenReturn(Optional.empty());
    when(auditReader.readByTraceId(eq(TRACE), any(), any()))
        .thenReturn(
            new AuditPage(
                new AuditSlice<>(
                    List.of(
                        llm(3, SESSION_B, true, 99, 99, 198), llm(2, SESSION_A, true, 10, 20, 30)),
                    false,
                    null),
                new AuditSlice<>(
                    List.of(
                        tool(9, "web:ghost:default", "ghost_tool"), tool(8, SESSION_A, "http_get")),
                    false,
                    null),
                AuditUsage.aggregate(List.of())));

    try (PrincipalContext.Scope ignored = PrincipalContext.open(ALICE)) {
      mvc.perform(get("/api/v1/audit/traces/" + TRACE))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.code").value(0))
          .andExpect(jsonPath("$.data.traceId").value(TRACE))
          .andExpect(jsonPath("$.data.llmCalls.items.length()").value(1))
          .andExpect(jsonPath("$.data.llmCalls.items[0].id").value(2))
          .andExpect(jsonPath("$.data.toolInvocations.items.length()").value(1))
          .andExpect(jsonPath("$.data.toolInvocations.items[0].id").value(8))
          .andExpect(jsonPath("$.data.usage.promptTokens").value(10))
          .andExpect(jsonPath("$.data.usage.llmCallCount").value(1));
    }
  }

  @Test
  @DisplayName("按 traceId：未认证 401，不查审计")
  void byTraceUnauthenticatedReturns401() throws Exception {
    try (PrincipalContext.Scope ignored = PrincipalContext.open(Principal.ANONYMOUS)) {
      mvc.perform(get("/api/v1/audit/traces/" + TRACE))
          .andExpect(status().isUnauthorized())
          .andExpect(jsonPath("$.code").value(401));
    }
    verify(auditReader, never()).readByTraceId(anyString(), any(), any());
  }

  @Test
  @DisplayName("traceId 含 CRLF 时不污染日志：换行被替换为下划线，JSON 仍可解析")
  void traceIdWithCrlfIsSanitizedInLogs() throws Exception {
    when(auditReader.readByTraceId(anyString(), any(), any()))
        .thenReturn(
            new AuditPage(AuditSlice.empty(), AuditSlice.empty(), AuditUsage.aggregate(List.of())));

    Logger logger = (Logger) LoggerFactory.getLogger(AuditQueryApiController.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    ApiResponse<TraceAuditView> response;
    try (PrincipalContext.Scope ignored = PrincipalContext.open(ALICE)) {
      // 路径变量解码后就是真实 CRLF——直接调用控制器，绕开 MockMvc 对控制字符的路径限制。
      response = controller.byTrace(TRACE + "\r\nINJECTED", 50, null, 50, null);
    } finally {
      logger.detachAppender(appender);
      appender.stop();
    }

    assertThat(response.getCode()).isZero();
    List<String> messages = new ArrayList<>();
    for (ILoggingEvent event : appender.list) {
      messages.add(event.getFormattedMessage());
    }
    assertThat(messages).isNotEmpty();
    assertThat(messages).allMatch(message -> !message.contains("\r") && !message.contains("\n"));
    assertThat(messages).anyMatch(message -> message.contains("INJECTED"));
  }

  private static AuditPage page() {
    List<RunAuditReader.LlmCallAuditRecord> calls =
        List.of(llm(2, SESSION_A, true, 10, 20, 30), llm(1, SESSION_A, true, 1, 2, 3));
    return new AuditPage(
        new AuditSlice<>(calls, true, 2L),
        new AuditSlice<>(List.of(tool(5, SESSION_A, "http_get")), false, null),
        AuditUsage.aggregate(calls));
  }

  private static RunAuditReader.LlmCallAuditRecord llm(
      long id, String sessionId, boolean success, int prompt, int completion, int total) {
    return new RunAuditReader.LlmCallAuditRecord(
        id,
        sessionId,
        "run-" + sessionId,
        true,
        1,
        "deepseek",
        "deepseek-chat",
        new Usage(prompt, completion, total, 0, 0),
        TRACE,
        success,
        null,
        12L,
        NOW);
  }

  private static RunAuditReader.ToolInvocationAuditRecord tool(
      long id, String sessionId, String toolName) {
    return new RunAuditReader.ToolInvocationAuditRecord(
        id,
        sessionId,
        "run-" + sessionId,
        true,
        "call-1",
        "REAL",
        toolName,
        true,
        null,
        5L,
        TRACE,
        NOW);
  }
}
