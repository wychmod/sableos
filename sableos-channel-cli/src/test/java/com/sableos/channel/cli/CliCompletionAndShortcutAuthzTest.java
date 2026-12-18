package com.sableos.channel.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.sableos.core.agent.AgentService;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.security.Principal;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.core.session.SessionManager.OpenIntent;
import com.sableos.core.terminal.SequentialTerminalInputArbiter;
import com.sableos.core.terminal.ShortcutCommandRegistry;
import com.sableos.core.terminal.ShortcutKind;
import com.sableos.core.terminal.TerminalRenderMode;
import com.sableos.core.terminal.TerminalShortcutCommand;
import com.sableos.core.tool.ToolAuthorizationDecision;
import com.sableos.core.tool.ToolAuthorizationService;
import com.sableos.core.tool.ToolDenialReason;
import com.sableos.core.tool.ToolExecutionMode;
import com.sableos.core.tool.ToolInvocationAuditor;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 026：跳过补全直接键入未授权快捷命令时仍实时拒绝，落 DENIED 审计且不调用引擎。 */
class CliCompletionAndShortcutAuthzTest {

  private final AgentService agentService = mock(AgentService.class);
  private final SessionManager sessionManager = mock(SessionManager.class);
  private final ToolAuthorizationService authorization = mock(ToolAuthorizationService.class);
  private final ToolInvocationAuditor auditor = mock(ToolInvocationAuditor.class);
  private final ProfileRegistry profiles = mock(ProfileRegistry.class);

  @Test
  @DisplayName("恢复历史会话时 Agent 已撤销，不能显示已连接")
  void missingAgentCannotResumeSession() {
    Session session = new Session("cli:user-a:deleted", "deleted", "cli", "user-a");
    when(sessionManager.get(session.id())).thenReturn(Optional.of(session));
    CliChannel channel =
        new CliChannel(
            agentService,
            sessionManager,
            new CliChannelDependencies(
                null, null, null, null, profiles, auditor, Principal.ANONYMOUS));
    ByteArrayOutputStream buffer = new ByteArrayOutputStream();
    try (PrintStream out = new PrintStream(buffer, true, StandardCharsets.UTF_8)) {
      assertThat(channel.openConversation("default", "user-a", false, session.id(), out)).isNull();
    }
    assertThat(buffer.toString(StandardCharsets.UTF_8)).contains("未注册").doesNotContain("已连接");
  }

  @Test
  @DisplayName("显式键入未授权 /run-shell：拒绝、审计 DENIED、零次引擎调用")
  void deniedShortcutNeverReachesEngine() {
    Profile profile =
        new Profile(
            "agent-alpha", "测试", null, null, List.of("shell_exec"), null, null, null, null, null);
    when(profiles.get("agent-alpha")).thenReturn(profile);
    ToolAuthorizationDecision deny =
        ToolAuthorizationDecision.deny(
            ToolDenialReason.RUN_GRANT_DENIED, "[DENIED:RUN_GRANT_DENIED] 未授权");
    when(authorization.authorizeExecution(any(), any(), eq("shell_exec"))).thenReturn(deny);
    TerminalShortcutCommand runShell =
        new TerminalShortcutCommand(
            "run-shell",
            "执行 shell",
            ShortcutKind.CUSTOM_TOOL,
            null,
            "shell_exec",
            Set.of("shell_exec"),
            Map.of(),
            true);
    ShortcutCommandRegistry registry =
        new ShortcutCommandRegistry(List.of(runShell), authorization);
    Session session = new Session("cli:user-a:agent-alpha:current", "agent-alpha", "cli", "user-a");
    when(sessionManager.open("cli", "user-a", "agent-alpha", OpenIntent.USAGE)).thenReturn(session);

    CliChannel channel =
        new CliChannel(
            agentService,
            sessionManager,
            new CliChannelDependencies(
                null, null, null, registry, profiles, auditor, Principal.ANONYMOUS));
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    channel.run(
        new CliChatOptions(
            "agent-alpha",
            "user-a",
            false,
            null,
            false,
            null,
            null,
            null,
            TerminalRenderMode.PLAIN,
            20),
        new SequentialTerminalInputArbiter(
            new BufferedReader(new StringReader("/run-shell rm -rf /\n/quit\n")),
            new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8)),
        new PrintStream(buf, true, StandardCharsets.UTF_8));

    verify(agentService, never()).process(any(), any());
    verify(auditor)
        .record(
            eq(session.id()),
            isNull(),
            eq("shortcut:run-shell:shell_exec"),
            eq("shell_exec"),
            isNull(),
            isNull(),
            eq(false),
            eq(deny.message()),
            eq(ToolExecutionMode.DENIED),
            eq(0L));
    assertThat(buf.toString(StandardCharsets.UTF_8)).contains("命令被拒绝").contains("未授权");
  }

  @Test
  @DisplayName("已授权 /read-report 展开后仍用原会话与原授权，未授权工具零授权")
  void authorizedShortcutKeepsOriginalSessionAndDoesNotWidenGrant() {
    Profile profile =
        new Profile(
            "agent-alpha", "测试", null, null, List.of("file_read"), null, null, null, null, null);
    when(profiles.get("agent-alpha")).thenReturn(profile);
    when(authorization.authorizeExecution(any(), any(), eq("file_read")))
        .thenReturn(ToolAuthorizationDecision.allow());
    TerminalShortcutCommand readReport =
        new TerminalShortcutCommand(
            "read-report",
            "读取报告",
            ShortcutKind.CUSTOM_TOOL,
            null,
            "file_read",
            Set.of("file_read"),
            Map.of("path", "docs/report-public.md"),
            true);
    ShortcutCommandRegistry registry =
        new ShortcutCommandRegistry(List.of(readReport), authorization);
    Session session = new Session("cli:user-a:agent-alpha:current", "agent-alpha", "cli", "user-a");
    when(sessionManager.open("cli", "user-a", "agent-alpha", OpenIntent.USAGE)).thenReturn(session);

    CliChannel channel =
        new CliChannel(
            agentService,
            sessionManager,
            new CliChannelDependencies(
                null, null, null, registry, profiles, auditor, Principal.ANONYMOUS));
    channel.run(
        new CliChatOptions(
            "agent-alpha",
            "user-a",
            false,
            null,
            false,
            null,
            null,
            null,
            TerminalRenderMode.PLAIN,
            20),
        new SequentialTerminalInputArbiter(
            new BufferedReader(new StringReader("/read-report\n/quit\n")),
            new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8)),
        new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));

    ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
    // 展开后仍交给同一个会话（同一 Profile + ToolGrant），CLI 不因命令而扩权。
    verify(agentService).process(eq(session), prompt.capture());
    assertThat(prompt.getValue()).contains("file_read").contains("docs/report-public.md");
    // 整轮只裁决过这一个工具：命令展开不会替未授权工具开口子。
    ArgumentCaptor<String> authorizedTools = ArgumentCaptor.forClass(String.class);
    verify(authorization, times(1)).authorizeExecution(any(), any(), authorizedTools.capture());
    assertThat(authorizedTools.getAllValues()).containsExactly("file_read");
  }

  @Test
  @DisplayName("CUSTOM_TOOL 快捷命令应用 defaultArgs，用户同名参数覆盖默认值")
  void customToolAppliesDefaultArgsAndUserOverride() {
    Profile profile =
        new Profile(
            "agent-alpha", "测试", null, null, List.of("todo_list"), null, null, null, null, null);
    when(profiles.get("agent-alpha")).thenReturn(profile);
    when(authorization.authorizeExecution(any(), any(), eq("todo_list")))
        .thenReturn(ToolAuthorizationDecision.allow());
    TerminalShortcutCommand listTodos =
        new TerminalShortcutCommand(
            "list-todos",
            "查看待办",
            ShortcutKind.CUSTOM_TOOL,
            null,
            "todo_list",
            Set.of("todo_list"),
            Map.of("status", "open", "limit", 10),
            true);
    ShortcutCommandRegistry registry =
        new ShortcutCommandRegistry(List.of(listTodos), authorization);
    Session session = new Session("cli:user-a:agent-alpha:current", "agent-alpha", "cli", "user-a");
    when(sessionManager.open("cli", "user-a", "agent-alpha", OpenIntent.USAGE)).thenReturn(session);

    CliChannel channel =
        new CliChannel(
            agentService,
            sessionManager,
            new CliChannelDependencies(
                null, null, null, registry, profiles, auditor, Principal.ANONYMOUS));
    channel.run(
        new CliChatOptions(
            "agent-alpha",
            "user-a",
            false,
            null,
            false,
            null,
            null,
            null,
            TerminalRenderMode.PLAIN,
            20),
        new SequentialTerminalInputArbiter(
            new BufferedReader(new StringReader("/list-todos limit=50 note=weekly\n/quit\n")),
            new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8)),
        new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));

    ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
    verify(agentService).process(eq(session), prompt.capture());
    assertThat(prompt.getValue())
        .contains("todo_list")
        .contains("status=open")
        .contains("limit=50")
        .doesNotContain("limit=10")
        .contains("note=weekly");
  }
}
