package com.sableos.web.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.ForbiddenException;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalType;
import com.sableos.core.security.SessionAction;
import com.sableos.core.security.UnauthenticatedException;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.core.task.SessionTodoItem;
import com.sableos.core.task.SessionTodoStore;
import com.sableos.web.GlobalExceptionHandler;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 024 / TC-024-01：会话清单端点的 HTTP 契约（固定 5 字段信封、401 / 403 / 404 顺序、归档会话按权回看）。 */
class SessionTodoApiControllerTest {

  private static final Principal USER =
      new Principal("user-a", PrincipalType.USER, Set.of(), Set.of());

  private SessionManager sessionManager;
  private SessionTodoStore sessionTodoStore;
  private AccessAuthorizer accessAuthorizer;
  private MockMvc mvc;

  @BeforeEach
  void setUp() {
    sessionManager = mock(SessionManager.class);
    sessionTodoStore = mock(SessionTodoStore.class);
    accessAuthorizer = mock(AccessAuthorizer.class);
    when(accessAuthorizer.requireAuthenticated(any())).thenReturn(USER);
    mvc =
        MockMvcBuilders.standaloneSetup(
                new SessionTodoApiController(sessionManager, sessionTodoStore, accessAuthorizer))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
  }

  @Test
  @DisplayName("读取清单：200 + 固定 5 字段信封 + 条目字段与 todo_write 同结构")
  void getSessionTodos() throws Exception {
    when(sessionManager.get("sess-a")).thenReturn(Optional.of(mock(Session.class)));
    when(sessionTodoStore.get("sess-a"))
        .thenReturn(
            List.of(
                new SessionTodoItem("读规格", SessionTodoItem.COMPLETED, null),
                new SessionTodoItem("写迁移", SessionTodoItem.IN_PROGRESS, "正在写迁移")));

    mvc.perform(get("/api/v1/sessions/sess-a/todos"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.message").value("ok"))
        .andExpect(jsonPath("$.timestamp").exists())
        .andExpect(jsonPath("$.traceId").value(org.hamcrest.Matchers.nullValue()))
        .andExpect(content().string(org.hamcrest.Matchers.containsString("\"traceId\"")))
        .andExpect(jsonPath("$.data.sessionId").value("sess-a"))
        .andExpect(jsonPath("$.data.items.length()").value(2))
        .andExpect(jsonPath("$.data.items[0].content").value("读规格"))
        .andExpect(jsonPath("$.data.items[0].status").value("completed"))
        .andExpect(jsonPath("$.data.items[1].activeForm").value("正在写迁移"));
  }

  @Test
  @DisplayName("从未写入或已清空：200 + 空数组，不 404")
  void emptyListReturnsEmptyArray() throws Exception {
    when(sessionManager.get("sess-a")).thenReturn(Optional.of(mock(Session.class)));
    when(sessionTodoStore.get("sess-a")).thenReturn(List.of());

    mvc.perform(get("/api/v1/sessions/sess-a/todos"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items.length()").value(0));
  }

  @Test
  @DisplayName("归档会话仍可按权回看：会话存在即放行，不看状态")
  void archivedSessionStillReadable() throws Exception {
    when(sessionManager.get("sess-archived")).thenReturn(Optional.of(mock(Session.class)));
    when(sessionTodoStore.get("sess-archived"))
        .thenReturn(List.of(new SessionTodoItem("归档前任务", SessionTodoItem.PENDING, null)));

    mvc.perform(get("/api/v1/sessions/sess-archived/todos"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[0].content").value("归档前任务"));
  }

  @Test
  @DisplayName("未认证：401 优先于 404，不泄露会话是否存在")
  void unauthenticatedReturns401BeforeLookup() throws Exception {
    when(accessAuthorizer.requireAuthenticated(any()))
        .thenThrow(new UnauthenticatedException("Authentication required"));

    mvc.perform(get("/api/v1/sessions/sess-x/todos"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value(401));
  }

  @Test
  @DisplayName("非属主：403，响应体不含任何任务内容")
  void forbiddenReturns403WithoutContent() throws Exception {
    when(sessionManager.get("sess-b")).thenReturn(Optional.of(mock(Session.class)));
    doThrow(new ForbiddenException("Access denied"))
        .when(accessAuthorizer)
        .requireSessionAccess(any(), any(Session.class), eq(SessionAction.READ));

    mvc.perform(get("/api/v1/sessions/sess-b/todos"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value(403))
        .andExpect(jsonPath("$.data").doesNotExist())
        .andExpect(
            result ->
                assertThat(result.getResponse().getContentAsString()).doesNotContain("items"));
  }

  @Test
  @DisplayName("会话不存在：404")
  void unknownSessionReturns404() throws Exception {
    when(sessionManager.get(anyString())).thenReturn(Optional.empty());

    mvc.perform(get("/api/v1/sessions/sess-x/todos"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value(404));
  }
}
