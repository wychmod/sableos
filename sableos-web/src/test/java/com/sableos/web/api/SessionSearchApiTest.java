package com.sableos.web.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sableos.core.agent.AgentService;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.security.Principal;
import com.sableos.core.security.SessionVisibility;
import com.sableos.core.session.InvalidSessionCursorException;
import com.sableos.core.session.SessionListItem;
import com.sableos.core.session.SessionManager;
import com.sableos.core.session.SessionPage;
import com.sableos.core.session.SessionQuery;
import com.sableos.web.GlobalExceptionHandler;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 026：{@code GET /api/v1/sessions/search} 的分页形状、筛选别名与失效游标映射。 */
class SessionSearchApiTest {

  private static final SessionListItem ITEM =
      new SessionListItem(
          "cli:user-a:agent-alpha:target-old-108",
          "agent-alpha",
          "cli",
          "user-a",
          "active",
          Instant.parse("2026-01-01T00:00:00Z"),
          Instant.parse("2026-01-02T00:00:00Z"),
          3,
          null,
          SessionVisibility.UNPROTECTED);

  private SessionManager sessionManager;
  private MockMvc mvc;

  @BeforeEach
  void setUp() {
    sessionManager = mock(SessionManager.class);
    SessionApiController controller =
        new SessionApiController(
            sessionManager,
            mock(ProfileRegistry.class),
            new AgentCallExecutor(mock(AgentService.class), Runnable::run));
    mvc =
        MockMvcBuilders.standaloneSetup(controller)
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
  }

  @Test
  @DisplayName("搜索成功返回 items / nextCursor / hasMore / limit，并透传筛选条件")
  void searchReturnsPageShape() throws Exception {
    when(sessionManager.search(any(), any()))
        .thenReturn(new SessionPage(List.of(ITEM), "next-token", true, 2));

    mvc.perform(
            get("/api/v1/sessions/search")
                .param("keyword", " target-old ")
                .param("agent", "agent-alpha")
                .param("status", "active")
                .param("limit", "2"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.data.items[0].id").value(ITEM.id()))
        .andExpect(jsonPath("$.data.items[0].messageCount").value(3))
        .andExpect(jsonPath("$.data.nextCursor").value("next-token"))
        .andExpect(jsonPath("$.data.hasMore").value(true))
        .andExpect(jsonPath("$.data.limit").value(2));

    ArgumentCaptor<SessionQuery> query = ArgumentCaptor.forClass(SessionQuery.class);
    ArgumentCaptor<Principal> principal = ArgumentCaptor.forClass(Principal.class);
    verify(sessionManager).search(query.capture(), principal.capture());
    assertThat(query.getValue().keyword()).isEqualTo("target-old");
    assertThat(query.getValue().profileName()).isEqualTo("agent-alpha");
    assertThat(principal.getValue().isAuthenticated()).isFalse();
  }

  @Test
  @DisplayName("profile 与 agent 指向不同 Agent 时按 400 拒绝")
  void conflictingAliasesRejected() throws Exception {
    mvc.perform(
            get("/api/v1/sessions/search")
                .param("profile", "agent-alpha")
                .param("agent", "agent-beta"))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName("游标失效返回固定 400 文案，不回显原始 token")
  void invalidCursorReturnsSafe400() throws Exception {
    String secretToken = "secret-cursor-token";
    when(sessionManager.search(any(), any()))
        .thenThrow(new InvalidSessionCursorException("锚点漂移: " + secretToken));

    mvc.perform(get("/api/v1/sessions/search").param("cursor", secretToken))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(400))
        .andExpect(jsonPath("$.message").value(InvalidSessionCursorException.SAFE_CLIENT_MESSAGE))
        .andExpect(
            result ->
                assertThat(result.getResponse().getContentAsString()).doesNotContain(secretToken));
  }
}
