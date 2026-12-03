package com.sableos.channel.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.sableos.core.agent.AgentService;
import com.sableos.core.security.Principal;
import com.sableos.core.security.SessionVisibility;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionListItem;
import com.sableos.core.session.SessionManager;
import com.sableos.core.session.SessionPage;
import com.sableos.core.terminal.SequentialTerminalInputArbiter;
import com.sableos.core.terminal.TerminalRenderMode;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 026：启动即选择会话，选中复用显式继续路径，取消不新建。 */
class CliInteractiveSessionSelectTest {

  private final AgentService agentService = mock(AgentService.class);
  private final SessionManager sessionManager = mock(SessionManager.class);

  @Test
  @DisplayName("选中搜索结果后进入原会话，不调用 open 新建")
  void selectingExistingSessionDoesNotCreateNew() {
    SessionListItem item =
        new SessionListItem(
            "cli:user-a:agent-alpha:old",
            "agent-alpha",
            "cli",
            "user-a",
            "active",
            Instant.parse("2026-01-01T00:00:00Z"),
            Instant.parse("2026-01-02T00:00:00Z"),
            2,
            null,
            SessionVisibility.UNPROTECTED);
    when(sessionManager.search(any(), any()))
        .thenReturn(new SessionPage(List.of(item), null, false, 20));
    Session existing = new Session(item.id(), "agent-alpha", "cli", "user-a");
    when(sessionManager.get(item.id())).thenReturn(Optional.of(existing));

    CliChannel channel = channelWithDependencies();
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    channel.run(options(true), arbiter("1\n/quit\n"), sink(buf));

    verify(sessionManager).get(item.id());
    verify(sessionManager, never()).open(any(), any(), any(), any());
    assertThat(buf.toString(StandardCharsets.UTF_8)).contains(item.id());
  }

  @Test
  @DisplayName("取消选择直接退出，不新建也不调用引擎")
  void cancellingSelectionCreatesNothing() {
    when(sessionManager.search(any(), any()))
        .thenReturn(new SessionPage(List.of(), null, false, 20));
    CliChannel channel = channelWithDependencies();
    ByteArrayOutputStream buf = new ByteArrayOutputStream();

    channel.run(options(true), arbiter("q\n"), sink(buf));

    verify(sessionManager, never()).open(any(), any(), any(), any());
    verify(agentService, never()).process(any(), any());
    assertThat(buf.toString(StandardCharsets.UTF_8)).contains("未选择会话。");
  }

  private CliChannel channelWithDependencies() {
    return new CliChannel(
        agentService,
        sessionManager,
        new CliChannelDependencies(null, null, null, null, null, null, Principal.ANONYMOUS));
  }

  private static CliChatOptions options(boolean select) {
    return new CliChatOptions(
        "agent-alpha",
        "user-a",
        false,
        null,
        select,
        null,
        null,
        null,
        TerminalRenderMode.PLAIN,
        20);
  }

  private static SequentialTerminalInputArbiter arbiter(String script) {
    return new SequentialTerminalInputArbiter(
        new BufferedReader(new StringReader(script)),
        new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
  }

  private static PrintStream sink(ByteArrayOutputStream buf) {
    return new PrintStream(buf, true, StandardCharsets.UTF_8);
  }
}
