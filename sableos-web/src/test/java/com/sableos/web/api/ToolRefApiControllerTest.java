package com.sableos.web.api;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sableos.core.prompt.ToolResultRef;
import com.sableos.core.prompt.ToolResultRefContent;
import com.sableos.core.prompt.ToolResultRefStatus;
import com.sableos.core.prompt.ToolResultRefStore;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.DefaultAccessAuthorizer;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalContext;
import com.sableos.core.security.SessionVisibility;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.web.GlobalExceptionHandler;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 019 T014：TC-019-03 401 / 403 / 404、5 字段信封、BudgetExceeded → 400。 */
class ToolRefApiControllerTest {

  private static final String SESSION_A = "web:alice:daily";
  private static final String SESSION_B = "web:bob:daily";
  private static final Principal ALICE =
      new Principal(
          "alice",
          com.sableos.core.security.PrincipalType.USER,
          java.util.Set.of(),
          java.util.Set.of());
  private static final Principal BOB =
      new Principal(
          "bob",
          com.sableos.core.security.PrincipalType.USER,
          java.util.Set.of(),
          java.util.Set.of());

  private SessionManager sessionManager;
  private ToolResultRefStore refStore;
  private AccessAuthorizer authorizer;
  private MockMvc mvc;

  @BeforeEach
  void setUp() {
    sessionManager = mock(SessionManager.class);
    refStore = mock(ToolResultRefStore.class);
    authorizer = new DefaultAccessAuthorizer(false);
    mvc =
        MockMvcBuilders.standaloneSetup(
                new ToolRefApiController(sessionManager, refStore, authorizer))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
  }

  @AfterEach
  void clearPrincipal() {
    PrincipalContext.clear();
  }

  private static Session protectedSession(String id, String owner) {
    Session session = new Session(id, "daily", "web", owner);
    session.bindOwnership(owner, SessionVisibility.PROTECTED);
    return session;
  }

  @Test
  @DisplayName("未认证访问回查端点返回401且不查引用表")
  void unauthenticatedReturns401() throws Exception {
    try (PrincipalContext.Scope ignored = PrincipalContext.open(Principal.ANONYMOUS)) {
      mvc.perform(get("/api/v1/sessions/" + SESSION_A + "/tool-refs/tref_1"))
          .andExpect(status().isUnauthorized())
          .andExpect(jsonPath("$.code").value(401))
          .andExpect(jsonPath("$.data").doesNotExist())
          .andExpect(jsonPath("$.timestamp").exists())
          .andExpect(jsonPath("$.traceId").doesNotExist());
    }
    org.mockito.Mockito.verifyNoInteractions(refStore);
  }

  @Test
  @DisplayName("非属主跨会话访问返回403且零内容泄露")
  void crossSessionReturns403WithoutLeak() throws Exception {
    when(sessionManager.get(SESSION_A))
        .thenReturn(Optional.of(protectedSession(SESSION_A, "alice")));
    when(refStore.readContent(SESSION_A, "tref_1", 0, 20000))
        .thenReturn(Optional.of(detail(SESSION_A, "tref_1", "ALICE_SECRET_CONTENT")));

    try (PrincipalContext.Scope ignored = PrincipalContext.open(BOB)) {
      mvc.perform(get("/api/v1/sessions/" + SESSION_A + "/tool-refs/tref_1"))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.code").value(403))
          .andExpect(content().string(not(containsString("ALICE_SECRET_CONTENT"))));
    }
    org.mockito.Mockito.verify(refStore, org.mockito.Mockito.never())
        .readContent(
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyInt(),
            org.mockito.ArgumentMatchers.anyInt());
  }

  @Test
  @DisplayName("属主可回查原文，信封5字段完整")
  void ownerReadsContent() throws Exception {
    when(sessionManager.get(SESSION_A))
        .thenReturn(Optional.of(protectedSession(SESSION_A, "alice")));
    when(refStore.readContent(SESSION_A, "tref_1", 0, 20000))
        .thenReturn(Optional.of(detail(SESSION_A, "tref_1", "完整原文内容")));

    try (PrincipalContext.Scope ignored = PrincipalContext.open(ALICE)) {
      mvc.perform(get("/api/v1/sessions/" + SESSION_A + "/tool-refs/tref_1"))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.code").value(0))
          .andExpect(jsonPath("$.message").value("ok"))
          .andExpect(jsonPath("$.data.refId").value("tref_1"))
          .andExpect(jsonPath("$.data.status").value("AVAILABLE"))
          .andExpect(jsonPath("$.data.content").value("完整原文内容"))
          .andExpect(jsonPath("$.timestamp").exists())
          .andExpect(jsonPath("$.traceId").hasJsonPath());
    }
  }

  @Test
  @DisplayName("借会话B探测会话A的refId返回404（无记录、无泄露）")
  void probingOtherSessionRefReturns404() throws Exception {
    when(sessionManager.get(SESSION_B)).thenReturn(Optional.of(protectedSession(SESSION_B, "bob")));
    when(refStore.readContent(SESSION_B, "tref_from_a", 0, 20000)).thenReturn(Optional.empty());

    try (PrincipalContext.Scope ignored = PrincipalContext.open(BOB)) {
      mvc.perform(get("/api/v1/sessions/" + SESSION_B + "/tool-refs/tref_from_a"))
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.code").value(404));
    }
  }

  @Test
  @DisplayName("offsetChars / maxChars 越界返回400")
  void invalidPagingReturns400() throws Exception {
    when(sessionManager.get(SESSION_A))
        .thenReturn(Optional.of(protectedSession(SESSION_A, "alice")));

    try (PrincipalContext.Scope ignored = PrincipalContext.open(ALICE)) {
      mvc.perform(
              get("/api/v1/sessions/" + SESSION_A + "/tool-refs/tref_1").param("offsetChars", "-1"))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value(400))
          .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON));

      mvc.perform(
              get("/api/v1/sessions/" + SESSION_A + "/tool-refs/tref_1")
                  .param("maxChars", "999999"))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value(400));
    }
  }

  @Test
  @DisplayName("会话不存在返回404且不查引用表")
  void missingSessionReturns404() throws Exception {
    when(sessionManager.get(SESSION_A)).thenReturn(Optional.empty());

    try (PrincipalContext.Scope ignored = PrincipalContext.open(ALICE)) {
      mvc.perform(get("/api/v1/sessions/" + SESSION_A + "/tool-refs/tref_1"))
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.code").value(404));
    }
  }

  @Test
  @DisplayName("legacy 构造器：enforced=false 时未认证但未受保护会话可读")
  void unprotectedSessionIsReadableByAnonymous() throws Exception {
    Session unprotected = new Session(SESSION_A, "daily", "web", "alice");
    when(sessionManager.get(SESSION_A)).thenReturn(Optional.of(unprotected));
    when(refStore.readContent(SESSION_A, "tref_1", 0, 20000))
        .thenReturn(Optional.of(detail(SESSION_A, "tref_1", "public")));

    // 带三参构造器（无 SecurityProperties）时 requireAuthenticated 仍会拦匿名：
    // 该端点属于 018 新入口，本地模式同样要求先认证（401），与 RunApiController 同口径。
    try (PrincipalContext.Scope ignored = PrincipalContext.open(Principal.ANONYMOUS)) {
      mvc.perform(get("/api/v1/sessions/" + SESSION_A + "/tool-refs/tref_1"))
          .andExpect(status().isUnauthorized());
    }
  }

  private static ToolResultRefContent detail(String sessionId, String refId, String content) {
    ToolResultRef metadata =
        new ToolResultRef(
            refId,
            sessionId,
            "run-1",
            null,
            null,
            3,
            "web_fetch",
            content.length(),
            10,
            "[tref_compact]",
            "sha",
            "INLINE_CACHE",
            null,
            ToolResultRefStatus.AVAILABLE,
            Instant.parse("2026-12-03T08:00:00Z"),
            null);
    return new ToolResultRefContent(
        metadata,
        ToolResultRefStatus.AVAILABLE,
        content,
        0,
        content.length(),
        content.length(),
        false,
        null);
  }

  @SuppressWarnings("unused")
  private static List<ToolResultRef> emptyList() {
    return List.of();
  }
}
