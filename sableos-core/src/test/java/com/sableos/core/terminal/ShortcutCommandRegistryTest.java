package com.sableos.core.terminal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sableos.core.profile.Profile;
import com.sableos.core.tool.ToolAuthorizationDecision;
import com.sableos.core.tool.ToolAuthorizationService;
import com.sableos.core.tool.ToolDenialReason;
import com.sableos.core.tool.ToolGrant;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 026：快捷命令三道防线——未授权不进补全、显式键入仍实时拒绝、内置命令不可覆盖。 */
class ShortcutCommandRegistryTest {

  private static final Profile PROFILE =
      new Profile(
          "agent", "测试 Agent", null, null, List.of("shell_exec"), null, null, null, null, null);
  private static final ToolGrant GRANT = ToolGrant.fromProfile(PROFILE);
  private static final ToolAuthorizationDecision DENY =
      ToolAuthorizationDecision.deny(
          ToolDenialReason.RUN_GRANT_DENIED, "[DENIED:RUN_GRANT_DENIED] 未授权");

  private final TerminalShortcutCommand readReport =
      new TerminalShortcutCommand(
          "read-report",
          "读取报告并总结",
          ShortcutKind.CUSTOM_PROMPT,
          "阅读 {files}：{args}",
          null,
          Set.of(),
          Map.of(),
          true);
  private final TerminalShortcutCommand runShell =
      new TerminalShortcutCommand(
          "run-shell",
          "执行 shell",
          ShortcutKind.CUSTOM_TOOL,
          null,
          "shell_exec",
          Set.of("shell_exec"),
          Map.of(),
          true);

  @Test
  @DisplayName("所需工具被拒时命令不进入补全，显式执行仍被拒绝")
  void unauthorizedCommandHiddenAndDenied() {
    ToolAuthorizationService authorization = mock(ToolAuthorizationService.class);
    when(authorization.authorizeExecution(any(), any(), eq("shell_exec"))).thenReturn(DENY);
    ShortcutCommandRegistry registry =
        new ShortcutCommandRegistry(List.of(readReport, runShell), authorization);

    assertThat(registry.listAvailable(PROFILE, GRANT))
        .extracting(TerminalShortcutCommand::name)
        .contains("read-report")
        .doesNotContain("run-shell");
    assertThat(registry.complete("/run", PROFILE, GRANT)).isEmpty();

    ShortcutResolution resolution = registry.resolveForExecution("/run-shell", PROFILE, GRANT);

    assertThat(resolution.allowed()).isFalse();
    assertThat(resolution.deniedToolName()).isEqualTo("shell_exec");
    assertThat(resolution.denialDecision()).isSameAs(DENY);
  }

  @Test
  @DisplayName("工具已授权时命令可补全并放行；内置命令始终可用")
  void authorizedCommandVisibleAndAllowed() {
    ToolAuthorizationService authorization = mock(ToolAuthorizationService.class);
    when(authorization.authorizeExecution(any(), any(), any()))
        .thenReturn(ToolAuthorizationDecision.allow());
    ShortcutCommandRegistry registry =
        new ShortcutCommandRegistry(List.of(readReport, runShell), authorization);

    assertThat(registry.complete("/run", PROFILE, GRANT))
        .extracting(TerminalShortcutCommand::name)
        .containsExactly("run-shell");
    assertThat(registry.resolveForExecution("run-shell", PROFILE, GRANT).allowed()).isTrue();
    assertThat(registry.resolveForExecution("/help", PROFILE, GRANT).allowed()).isTrue();
  }

  @Test
  @DisplayName("YAML 加载跳过保留名、非法名与重复声明，文件缺失时降级为仅内置")
  void loadsYamlAndRejectsReservedNames(@TempDir Path workspace) throws IOException {
    Path file = workspace.resolve("cli_commands.yaml");
    Files.writeString(
        file,
        """
        version: 1
        commands:
          - name: read-report
            description: 读取报告
            kind: CUSTOM_PROMPT
            promptTemplate: "阅读 {files}：{args}"
          - name: help
            description: 试图覆盖内置
            kind: CUSTOM_PROMPT
            promptTemplate: "x"
          - name: Bad Name
            description: 非法名
            kind: CUSTOM_PROMPT
            promptTemplate: "x"
          - name: read-report
            description: 重复
            kind: CUSTOM_PROMPT
            promptTemplate: "x"
        """);
    ToolAuthorizationService authorization = mock(ToolAuthorizationService.class);
    when(authorization.authorizeExecution(any(), any(), any()))
        .thenReturn(ToolAuthorizationDecision.allow());

    ShortcutCommandRegistry registry = ShortcutCommandRegistry.load(file, authorization);

    assertThat(registry.findRegistered("read-report")).isPresent();
    assertThat(registry.findRegistered("help")).isEmpty();
    assertThat(
            ShortcutCommandRegistry.load(workspace.resolve("missing.yaml"), authorization)
                .findRegistered("read-report"))
        .isEmpty();
  }
}
