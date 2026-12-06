package com.sableos.web.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.lessThanOrEqualTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sableos.core.agent.AgentService;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.security.Principal;
import com.sableos.core.security.SessionVisibility;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.core.session.SessionManager.OpenIntent;
import com.sableos.web.GlobalExceptionHandler;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 会话四端点的 HTTP 契约：校验、404、只调用一次统一入口、历史截断、软归档。 */
class SessionApiControllerTest {

  private static final String SESSION_ID = "web:alice:default";

  private SessionManager sessionManager;
  private ProfileRegistry profileRegistry;
  private AgentService agentService;
  private MockMvc mvc;

  @BeforeEach
  void setUp() {
    sessionManager = mock(SessionManager.class);
    profileRegistry = mock(ProfileRegistry.class);
    agentService = mock(AgentService.class);
    AsyncTaskExecutor executor = Runnable::run;
    SessionApiController controller =
        new SessionApiController(
            sessionManager, profileRegistry, new AgentCallExecutor(agentService, executor));
    mvc =
        MockMvcBuilders.standaloneSetup(controller)
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
  }

  @Test
  @DisplayName("消息超过32KB_返回400且不调用处理入口")
  void oversizedMessageReturns400WithoutCallingAgent() throws Exception {
    String body = "{\"content\":\"" + "x".repeat(ApiConstraints.MAX_MESSAGE_CHARS + 1) + "\"}";

    mvc.perform(
            post("/api/v1/sessions/" + SESSION_ID + "/messages")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body.getBytes(StandardCharsets.UTF_8)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(400));

    verify(agentService, never()).process(any(), any());
  }

  @Test
  @DisplayName("会话不存在_发消息返回404")
  void missingSessionReturns404OnSend() throws Exception {
    when(sessionManager.get(SESSION_ID)).thenReturn(Optional.empty());

    mvc.perform(
            post("/api/v1/sessions/" + SESSION_ID + "/messages")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"content\":\"你好\"}".getBytes(StandardCharsets.UTF_8)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value(404))
        .andExpect(jsonPath("$.message").value("会话不存在: " + SESSION_ID));
  }

  @Test
  @DisplayName("正常发消息_处理入口恰被调用一次并返回答复")
  void normalSendCallsAgentExactlyOnce() throws Exception {
    Session session = newSession();
    when(sessionManager.get(SESSION_ID)).thenReturn(Optional.of(session));
    when(agentService.process(eq(session), eq("你好"))).thenReturn("你好，有什么可以帮你");

    mvc.perform(
            post("/api/v1/sessions/" + SESSION_ID + "/messages")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"content\":\"你好\"}".getBytes(StandardCharsets.UTF_8)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.data.reply").value("你好，有什么可以帮你"));

    verify(agentService).process(eq(session), eq("你好"));
  }

  @Test
  @DisplayName("建会话_使用web渠道与缺省用户并返回会话视图")
  void createUsesWebChannelAndAnonymousUser() throws Exception {
    Session session = new Session("web:anonymous:default", "default", "web", "anonymous");
    when(profileRegistry.exists("default")).thenReturn(true);
    when(sessionManager.openOwned(
            "web", "anonymous", "default", OpenIntent.USAGE, null, SessionVisibility.UNPROTECTED))
        .thenReturn(session);

    mvc.perform(
            post("/api/v1/sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"profile\":\"default\"}".getBytes(StandardCharsets.UTF_8)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.id").value("web:anonymous:default"))
        .andExpect(jsonPath("$.data.channel").value("web"))
        .andExpect(jsonPath("$.data.userId").value("anonymous"));

    verify(sessionManager)
        .openOwned(
            "web", "anonymous", "default", OpenIntent.USAGE, null, SessionVisibility.UNPROTECTED);
  }

  @Test
  @DisplayName("建会话_newConversation为true时显式新开")
  void createWithNewConversationUsesNewIntent() throws Exception {
    Session session = new Session("web:anonymous:default:fresh", "default", "web", "anonymous");
    when(profileRegistry.exists("default")).thenReturn(true);
    when(sessionManager.openOwned(
            "web", "anonymous", "default", OpenIntent.NEW, null, SessionVisibility.UNPROTECTED))
        .thenReturn(session);

    mvc.perform(
            post("/api/v1/sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"profile\":\"default\",\"newConversation\":true}"
                        .getBytes(StandardCharsets.UTF_8)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.id").value("web:anonymous:default:fresh"));

    verify(sessionManager)
        .openOwned(
            "web", "anonymous", "default", OpenIntent.NEW, null, SessionVisibility.UNPROTECTED);
  }

  @Test
  @DisplayName("建会话_未注册Agent返回404")
  void createUnknownAgentReturns404() throws Exception {
    when(profileRegistry.exists("ghost")).thenReturn(false);

    mvc.perform(
            post("/api/v1/sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"profile\":\"ghost\"}".getBytes(StandardCharsets.UTF_8)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value(404));
  }

  @Test
  @DisplayName("建会话_缺profile返回400")
  void createWithoutProfileReturns400() throws Exception {
    mvc.perform(
            post("/api/v1/sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"userId\":\"alice\"}".getBytes(StandardCharsets.UTF_8)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(400));
  }

  @Test
  @DisplayName("查历史_最多返回最近100条")
  void historyReturnsAtMostLast100Messages() throws Exception {
    Session session = newSession();
    for (int i = 0; i < 150; i++) {
      session.appendUserMessage("m" + i);
    }
    when(sessionManager.get(SESSION_ID)).thenReturn(Optional.of(session));

    mvc.perform(get("/api/v1/sessions/" + SESSION_ID))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.messages", hasSize(100)))
        .andExpect(jsonPath("$.data.messages[0].content").value("m50"))
        .andExpect(jsonPath("$.data.messages[99].content").value("m149"));
  }

  @Test
  @DisplayName("会话列表_返回摘要且不带完整对话正文")
  void listReturnsSummariesWithoutMessages() throws Exception {
    Session session = newSession();
    session.appendUserMessage("你好");
    when(sessionManager.listRecentVisible(
            ApiConstraints.MAX_SESSION_LIST, null, Principal.ANONYMOUS))
        .thenReturn(List.of(session));

    mvc.perform(get("/api/v1/sessions"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data", hasSize(1)))
        .andExpect(jsonPath("$.data[0].id").value(SESSION_ID))
        .andExpect(jsonPath("$.data[0].profileName").value("default"))
        .andExpect(jsonPath("$.data[0].messageCount").value(1))
        .andExpect(jsonPath("$.data[0].messages").doesNotExist());
  }

  @Test
  @DisplayName("会话列表_status参数下推给存储层而不是在内存里过滤")
  void listPassesStatusDownToStore() throws Exception {
    Session archived =
        Session.rehydrate(
            "web:bob:default",
            "default",
            "web",
            "bob",
            "archived",
            Instant.now(),
            Instant.now(),
            null);
    when(sessionManager.listRecentVisible(
            ApiConstraints.MAX_SESSION_LIST, "archived", Principal.ANONYMOUS))
        .thenReturn(List.of(archived));

    mvc.perform(get("/api/v1/sessions").param("status", "archived"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data", hasSize(1)))
        .andExpect(jsonPath("$.data[0].id").value("web:bob:default"));

    verify(sessionManager)
        .listRecentVisible(ApiConstraints.MAX_SESSION_LIST, "archived", Principal.ANONYMOUS);
  }

  @Test
  @DisplayName("会话列表_status为空白时按不过滤处理")
  void listBlankStatusMeansNoFilter() throws Exception {
    when(sessionManager.listRecentVisible(
            ApiConstraints.MAX_SESSION_LIST, null, Principal.ANONYMOUS))
        .thenReturn(List.of(newSession()));

    mvc.perform(get("/api/v1/sessions").param("status", "  "))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data", hasSize(1)));

    verify(sessionManager)
        .listRecentVisible(eq(ApiConstraints.MAX_SESSION_LIST), isNull(), eq(Principal.ANONYMOUS));
  }

  @Test
  @DisplayName("归档_成功返回200并调用软归档")
  void archiveReturns200() throws Exception {
    when(sessionManager.get(SESSION_ID)).thenReturn(Optional.of(newSession()));
    when(sessionManager.archive(SESSION_ID)).thenReturn(true);

    mvc.perform(delete("/api/v1/sessions/" + SESSION_ID))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(0));

    verify(sessionManager).archive(SESSION_ID);
  }

  @Test
  @DisplayName("归档不存在的会话_返回404")
  void archiveMissingSessionReturns404() throws Exception {
    when(sessionManager.archive("missing")).thenReturn(false);

    mvc.perform(delete("/api/v1/sessions/missing"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.message").value("会话不存在: missing"));
  }

  @Test
  @DisplayName("默认列表_无分页参数仍是 5 字段数组形状，且不泄露他人受保护会话")
  void defaultListKeepsArrayShapeAndHidesProtectedSessions() throws Exception {
    List<Session> all = new ArrayList<>();
    for (int index = 0; index < 5; index++) {
      all.add(protectedSession("web:user-b:default:secret-" + index, "user-b"));
    }
    for (int index = 0; index < 120; index++) {
      all.add(openSession("web:alice:default:open-" + index));
    }
    stubListRecent(all);

    MvcResult result =
        mvc.perform(get("/api/v1/sessions"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data").isArray())
            .andExpect(jsonPath("$.data", hasSize(lessThanOrEqualTo(100))))
            .andExpect(jsonPath("$.data[0].messages").doesNotExist())
            .andReturn();

    assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
        .contains("\"code\"")
        .contains("\"message\"")
        .contains("\"data\"")
        .contains("\"timestamp\"")
        .contains("\"traceId\"")
        .contains("open-0")
        .doesNotContain("secret-")
        .doesNotContain("nextCursor");
    // 精确条数与「受保护会话不占名额」由存储层真库断言（JpaSessionSearchTest），此处只钉住契约形状与下推的 limit。
    verify(sessionManager).listRecent(ApiConstraints.MAX_SESSION_LIST, null);
  }

  @Test
  @DisplayName("试跑临时会话_普通会话路由统一404")
  void preflightSessionIsHiddenFromNormalSessionRoutes() throws Exception {
    String preflightId = "preflight:operator:default:1";
    Session preflight =
        Session.rehydrate(
            preflightId,
            "default",
            "preflight",
            "operator",
            "active",
            Instant.now(),
            Instant.now(),
            null,
            "operator",
            SessionVisibility.PROTECTED,
            0L);
    when(sessionManager.get(preflightId)).thenReturn(Optional.of(preflight));

    mvc.perform(get("/api/v1/sessions/" + preflightId))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value(404))
        .andExpect(jsonPath("$.message").value("会话不存在"));
    mvc.perform(delete("/api/v1/sessions/" + preflightId))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value(404))
        .andExpect(jsonPath("$.message").value("会话不存在"));

    verify(sessionManager, never()).archive(preflightId);
  }

  /** 存储侧按 limit 截断、可见性过滤走 {@code SessionManager} 的默认实现。 */
  private void stubListRecent(List<Session> all) {
    when(sessionManager.listRecent(anyInt(), isNull()))
        .thenAnswer(
            invocation -> all.stream().limit(invocation.getArgument(0, Integer.class)).toList());
    when(sessionManager.listRecentVisible(anyInt(), any(), any())).thenCallRealMethod();
  }

  private static Session openSession(String id) {
    return Session.rehydrate(
        id, "default", "web", "alice", "active", Instant.now(), Instant.now(), null);
  }

  private static Session protectedSession(String id, String owner) {
    return Session.rehydrate(
        id,
        "default",
        "web",
        "user-b",
        "active",
        Instant.now(),
        Instant.now(),
        null,
        owner,
        SessionVisibility.PROTECTED,
        0L);
  }

  private static Session newSession() {
    return Session.rehydrate(
        SESSION_ID, "default", "web", "alice", "active", Instant.now(), Instant.now(), null);
  }
}
