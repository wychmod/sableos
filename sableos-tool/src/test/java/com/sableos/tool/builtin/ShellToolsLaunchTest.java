package com.sableos.tool.builtin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.tool.ToolFailureException;
import com.sableos.tool.sandbox.SandboxViolationException;
import com.sableos.tool.sandbox.ShellArgumentPolicy;
import com.sableos.tool.sandbox.WhitelistPolicy;
import com.sableos.tool.sandbox.WhitelistSandbox;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 043 验收口径：**启动进程前的拒绝** 与 **启动后的失败** 必须可区分。
 *
 * <p>用 {@link ShellProcessLauncher} 的计数替身直接断言「拒绝路径启动调用为零」——这是任务要求的口径（不用静态 mock，
 * 也不引入新依赖）。获准路径与非零退出路径仍委托真实启动器起真进程，因为「退出码非零」本身就要求真进程退出。
 *
 * <p>{@code REAL} 表示进入工具 {@code execute()}；子进程是否启动由 {@link CountingLauncher#calls()} 单独核对。
 */
class ShellToolsLaunchTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static final boolean WINDOWS =
      System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");

  /** 参数策略：只放行 {@code echo hello ...} 这类查询式调用。 */
  private static final ShellArgumentPolicy POLICY =
      ShellArgumentPolicy.of(
          Map.of(
              "echo",
              new ShellArgumentPolicy.ExecutableRule(
                  List.of(),
                  List.of(),
                  List.of(),
                  Map.of("hello", new ShellArgumentPolicy.SubCommandRule(List.of(), true)))));

  // ---------- 启动前拒绝：程序白名单 ----------

  @Test
  @DisplayName("程序白名单拒绝_启动调用零次")
  void whitelistDenial_neverStartsProcess() {
    CountingLauncher launcher = new CountingLauncher();
    ShellTools tools = tools(Set.of("echo"), launcher);

    SandboxViolationException denied =
        catchThrowableOfType(
            () -> tools.shell("definitely-not-allowed-xyz", List.of("hello")),
            SandboxViolationException.class);

    assertThat(denied).as("程序白名单拒绝必须抛 SandboxViolationException").isNotNull();
    assertThat(denied.getMessage()).contains("命令不在白名单内");
    assertThat(launcher.calls()).as("程序白名单拒绝时绝不许启动进程").isZero();
  }

  // ---------- 启动前拒绝：参数策略 ----------

  @Test
  @DisplayName("参数策略拒绝_启动调用零次，且拒绝结果里没有 exitCode")
  void argumentPolicyDenial_neverStartsProcess() {
    CountingLauncher launcher = new CountingLauncher();
    ShellTools tools = tools(Set.of("echo"), launcher);

    SandboxViolationException denied =
        catchThrowableOfType(
            () -> tools.shell("echo", List.of("world")), SandboxViolationException.class);

    assertThat(denied).as("参数策略拒绝必须抛 SandboxViolationException").isNotNull();
    assertThat(denied.getMessage()).contains("参数策略拒绝").contains("world");
    assertThat(launcher.calls()).as("参数策略拒绝时绝不许启动进程").isZero();
    // 未启动就没有退出码：拒绝路径给的是纯文本原因，不是 CommandResult 的 JSON。
    assertThat(denied.getMessage()).doesNotContain("exitCode");
  }

  @Test
  @DisplayName("参数策略获准_启动一次并按 039 的结构化结果返回")
  void allowedArguments_startOnceAndSucceed() throws Exception {
    CountingLauncher launcher = new CountingLauncher();
    ShellTools tools = tools(Set.of("echo"), launcher);

    JsonNode result = MAPPER.readTree(tools.shell("echo", List.of("hello", "there")));

    assertThat(launcher.calls()).as("获准参数必须真的启动一次").isEqualTo(1);
    assertThat(result.path("exitCode").asInt()).isZero();
    assertThat(result.path("terminationStatus").asText()).isEqualTo("EXITED");
    assertThat(result.path("stdout").asText()).contains("hello there");
  }

  // ---------- 启动后失败：退出码非零 ----------

  @Test
  @DisplayName("进程已启动但退出码非零_结果带真实 exitCode，与「未启动」可区分")
  void launchedProcessFailingWithExitCode_carriesExitCode() throws Exception {
    CountingLauncher launcher = new CountingLauncher();
    // 空参数策略：只走程序白名单，确保这一侧是「真进程退出码」而不是策略拒绝。
    ShellTools tools = plainTools(launcher);

    ToolFailureException failure =
        catchThrowableOfType(
            () -> tools.shell(exitBinary(), exitArguments(7)), ToolFailureException.class);

    assertThat(failure).as("非零退出必须抛 ToolFailureException").isNotNull();
    assertThat(launcher.calls()).as("这一侧进程必须真的启动过").isEqualTo(1);
    JsonNode payload =
        MAPPER.readTree(failure.getMessage().substring(failure.getMessage().indexOf('{')));
    assertThat(payload.path("exitCode").asInt()).isEqualTo(7);
    assertThat(payload.path("terminationStatus").asText()).isEqualTo("EXITED");
  }

  @Test
  @DisplayName("启动失败（可执行文件不存在）_异常信息带命令名，且启动尝试计一次")
  void launchFailure_isReportedWithExecutableName() {
    CountingLauncher launcher = new CountingLauncher();
    // 该名字必须先过程序白名单，否则会停在「未获准」侧——这里要测的是「获准了、但真的起不来」。
    String missingBinary = "definitely-not-a-real-binary-xyz";
    ShellTools tools = plainTools(launcher, missingBinary);

    java.io.UncheckedIOException failure =
        catchThrowableOfType(
            () -> tools.shell(missingBinary, List.of()), java.io.UncheckedIOException.class);

    assertThat(failure).isNotNull();
    assertThat(failure.getMessage()).contains("命令启动失败");
    assertThat(launcher.calls()).as("启动尝试确实发生过（与策略拒绝的零次相反）").isEqualTo(1);
  }

  // ---------- 内部 ----------

  /** 计数替身：累计启动次数，并把真实启动委托给生产实现，保证获准路径仍是真进程。 */
  private static final class CountingLauncher implements ShellProcessLauncher {

    private final AtomicInteger counter = new AtomicInteger();

    @Override
    public Process start(List<String> command, Path directory) throws IOException {
      counter.incrementAndGet();
      // Windows 的 echo 是 cmd 内建命令。仅在测试启动器内映射这个固定用例，策略仍校验原始参数。
      if (WINDOWS && command.equals(List.of("echo", "hello", "there"))) {
        return ShellTools.defaultLauncher()
            .start(List.of("cmd", "/d", "/c", "echo hello there"), directory);
      }
      return ShellTools.defaultLauncher().start(command, directory);
    }

    int calls() {
      return counter.get();
    }
  }

  private static ShellToolProperties defaults() {
    return new ShellToolProperties(null, null, null);
  }

  private static ShellTools tools(Set<String> allowedCommands, CountingLauncher launcher) {
    return new ShellTools(sandbox(allowedCommands, POLICY), defaults(), launcher);
  }

  /** 只走程序白名单（无参数策略），并可自选白名单集合。 */
  private static ShellTools plainTools(CountingLauncher launcher, String... allowedCommands) {
    Set<String> allowed =
        (allowedCommands.length == 0) ? Set.of(exitBinary()) : Set.of(allowedCommands);
    return new ShellTools(sandbox(allowed, ShellArgumentPolicy.EMPTY), defaults(), launcher);
  }

  private static WhitelistSandbox sandbox(Set<String> allowedCommands, ShellArgumentPolicy policy) {
    WhitelistSandbox sandbox =
        WhitelistSandbox.withPolicy(new WhitelistPolicy(List.of(), allowedCommands, List.of()));
    sandbox.installShellArguments(policy);
    return sandbox;
  }

  /** 各平台能直接表达「退出码非零」的可执行文件。 */
  private static String exitBinary() {
    return WINDOWS ? "cmd" : "sh";
  }

  private static List<String> exitArguments(int code) {
    return WINDOWS ? List.of("/c", "exit " + code) : List.of("-c", "exit " + code);
  }
}
