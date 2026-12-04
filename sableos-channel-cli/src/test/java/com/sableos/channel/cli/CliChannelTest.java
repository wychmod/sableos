package com.sableos.channel.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.sableos.core.agent.AgentService;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.core.session.SessionManager.OpenIntent;
import com.sableos.core.terminal.TerminalRenderMode;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * CliChannel 交互壳验收（非课件 harness，属本节加的薄壳单测）：逐行转交引擎、打印回复、{@code /quit}/EOF 退出、空行跳过； 且 channel 以字面量
 * {@code "cli"} 作为三元组参数交给 SessionManager（自身不拼 session_id）。
 *
 * <p>026 TC-026-02 追加：默认/显式新开/指定会话三种意图的回归，以及「未知标识与冲突参数一律失败退出且零新建」。
 */
@ExtendWith(MockitoExtension.class)
class CliChannelTest {

  @Mock private AgentService agentService;
  @Mock private SessionManager sessionManager;

  private static BufferedReader reader(String script) {
    return new BufferedReader(
        new InputStreamReader(
            new ByteArrayInputStream(script.getBytes(StandardCharsets.UTF_8)),
            StandardCharsets.UTF_8));
  }

  private static PrintStream sink(ByteArrayOutputStream buf) {
    return new PrintStream(buf, true, StandardCharsets.UTF_8);
  }

  @Test
  @DisplayName("逐行转交引擎并打印回复_读到quit退出")
  void run_forwardsEachLine_andStopsOnQuit() {
    Session session = new Session("cli:u:default", "default", "cli", "u");
    when(sessionManager.open("cli", "u", "default", OpenIntent.USAGE)).thenReturn(session);
    when(agentService.process(eq(session), any())).thenReturn("回复");

    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    CliChannel channel = new CliChannel(agentService, sessionManager);
    channel.run("default", "u", reader("你好\n今天天气\n/quit\n被忽略\n"), sink(buf));

    verify(agentService, times(1)).process(session, "你好");
    verify(agentService, times(1)).process(session, "今天天气");
    verify(agentService, never()).process(session, "/quit");
    verify(agentService, never()).process(session, "被忽略");
    String printed = buf.toString(StandardCharsets.UTF_8);
    assertThat(printed).contains("回复").contains("再见。");
  }

  @Test
  @DisplayName("EOF等同退出_空行跳过不转交")
  void run_stopsOnEof_andSkipsBlankLines() {
    Session session = new Session("cli:u:default", "default", "cli", "u");
    when(sessionManager.open("cli", "u", "default", OpenIntent.USAGE)).thenReturn(session);
    when(agentService.process(eq(session), any())).thenReturn("回复");

    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    CliChannel channel = new CliChannel(agentService, sessionManager);
    // 一个空行 + 一句有效 + 无 /quit（EOF 结束）
    channel.run("default", "u", reader("\n你好\n"), sink(buf));

    verify(agentService, times(1)).process(session, "你好");
    verify(agentService, never()).process(session, "");
    assertThat(buf.toString(StandardCharsets.UTF_8)).contains("再见。");
  }

  @Test
  @DisplayName("默认进入_按使用面意图打开粘性会话，不走显式新开")
  void run_default_usesUsageIntentAndReusesStickySession() {
    Session sticky = new Session("cli:u:default", "default", "cli", "u");
    when(sessionManager.open("cli", "u", "default", OpenIntent.USAGE)).thenReturn(sticky);

    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    new CliChannel(agentService, sessionManager)
        .run("default", "u", false, null, reader("你好\n/quit\n"), sink(buf));

    verify(sessionManager).open("cli", "u", "default", OpenIntent.USAGE);
    verify(sessionManager, never()).open(any(), any(), any(), eq(OpenIntent.NEW));
    verify(agentService).process(sticky, "你好");
  }

  @Test
  @DisplayName("显式新开_走 NEW 意图，不复用粘性会话")
  void run_startNew_usesNewIntent() {
    Session fresh = new Session("cli:u:default:fresh", "default", "cli", "u");
    when(sessionManager.open("cli", "u", "default", OpenIntent.NEW)).thenReturn(fresh);

    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    new CliChannel(agentService, sessionManager)
        .run("default", "u", true, null, reader("/quit\n"), sink(buf));

    verify(sessionManager).open("cli", "u", "default", OpenIntent.NEW);
    verify(sessionManager, never()).open(any(), any(), any(), eq(OpenIntent.USAGE));
  }

  @Test
  @DisplayName("指定归档会话_显式进入原标识，不新开也不改写归档行")
  void run_explicitArchivedSession_entersOriginalIdWithoutCreating() {
    Session archived =
        Session.rehydrate(
            "cli:u:archived-agent",
            "archived-agent",
            "cli",
            "u",
            "archived",
            Instant.parse("2026-01-01T00:00:00Z"),
            Instant.parse("2026-01-02T00:00:00Z"),
            List.of());
    when(sessionManager.get("cli:u:archived-agent")).thenReturn(Optional.of(archived));

    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    new CliChannel(agentService, sessionManager)
        .run("default", "u", false, "cli:u:archived-agent", reader("继续\n/quit\n"), sink(buf));

    verify(sessionManager).get("cli:u:archived-agent");
    verify(sessionManager, never()).open(any(), any(), any(), any());
    verify(agentService).process(archived, "继续");
  }

  @Test
  @DisplayName("指定未知会话_失败退出且零新建、零引擎调用")
  void run_unknownSession_failsWithoutCreatingAnything() {
    when(sessionManager.get("cli:u:does-not-exist")).thenReturn(Optional.empty());

    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    new CliChannel(agentService, sessionManager)
        .run("default", "u", false, "cli:u:does-not-exist", reader("你好\n"), sink(buf));

    verify(sessionManager, never()).open(any(), any(), any(), any());
    verify(sessionManager, never()).getOrCreate(any(), any(), any());
    verify(sessionManager, never()).openOwned(any(), any(), any(), any(), any(), any());
    verify(agentService, never()).process(any(), any());
    assertThat(buf.toString(StandardCharsets.UTF_8))
        .contains("会话不存在: cli:u:does-not-exist")
        .doesNotContain("已连接");
  }

  @Test
  @DisplayName("--select 与 --new 或 --session 同时给出_构造即拒绝且零会话交互")
  void selectWithNewOrSession_isRejectedWithoutTouchingSessionManager() {
    assertThatThrownBy(
            () ->
                new CliChatOptions(
                    "default",
                    "u",
                    true,
                    null,
                    true,
                    null,
                    null,
                    null,
                    TerminalRenderMode.PLAIN,
                    20))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("--select");
    assertThatThrownBy(
            () ->
                new CliChatOptions(
                    "default",
                    "u",
                    false,
                    "cli:u:default",
                    true,
                    null,
                    null,
                    null,
                    TerminalRenderMode.PLAIN,
                    20))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("--select");

    verifyNoInteractions(sessionManager);
    verifyNoInteractions(agentService);
  }
}
