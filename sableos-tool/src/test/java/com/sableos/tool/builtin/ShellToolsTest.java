package com.sableos.tool.builtin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.tool.ToolResult;
import com.sableos.tool.ToolFailureException;
import com.sableos.tool.ToolRegistry;
import com.sableos.tool.sandbox.ActionType;
import com.sableos.tool.sandbox.PermissiveSandbox;
import com.sableos.tool.sandbox.SandboxAction;
import com.sableos.tool.sandbox.SandboxViolationException;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * ShellTools 的回归测试：真实进程 + OS 分支夹具（Windows cmd / Unix sh）。
 *
 * <p>039 把返回值从「stdout 字符串」改成固定键 JSON，断言随之按结构读；四条既有用例（echo / 白名单拦截 / 非零退出 / 超时）的语义
 * <b>一条都没削弱</b>，只是在原断言之外补了新结构。
 */
class ShellToolsTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static final boolean WINDOWS =
      System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");

  /** 大输出夹具的每路行数：400 行 × 6 字节远超测试用的 512 字节上限。 */
  private static final int BIG_OUTPUT_LINES = 400;

  private final ShellTools tools = new ShellTools(new PermissiveSandbox());

  // ---------- T007：配置默认值与启动期校验（FR-012） ----------

  @Test
  @DisplayName("T007 零配置默认值兼容现行为：超时 30 秒、每路保留 64 KiB")
  void properties_defaultsKeepExistingBehaviour() {
    ShellToolProperties properties = new ShellToolProperties(null, null, null);

    assertThat(properties.timeout()).isEqualTo(Duration.ofSeconds(30));
    assertThat(properties.stdoutMaxBytes()).isEqualTo(64 * 1024);
    assertThat(properties.stderrMaxBytes()).isEqualTo(64 * 1024);
  }

  @Test
  @DisplayName("T007 非法配置在启动期快速失败：timeout 非正数、上限小于 2 都直接拒绝")
  void properties_rejectInvalidValues() {
    assertThatThrownBy(() -> new ShellToolProperties(Duration.ZERO, null, null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("sableos.tools.shell.timeout");
    assertThatThrownBy(() -> new ShellToolProperties(Duration.ofSeconds(-1), null, null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("sableos.tools.shell.timeout");
    assertThatThrownBy(() -> new ShellToolProperties(null, 1, null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("stdout-max-bytes");
    assertThatThrownBy(() -> new ShellToolProperties(null, null, 0))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("stderr-max-bytes");
  }

  @Test
  @DisplayName("T007 配置构造器与显式构造器等价：超时与两路上限都真正生效")
  void properties_driveTheConstructorValues() {
    ShellTools configured =
        new ShellTools(
            new PermissiveSandbox(), new ShellToolProperties(Duration.ofSeconds(2), 8, 4));

    // 上限 8 字节 = 头 4 + 尾 4，输出必然超限；超时 2 秒对这条命令足够。
    JsonNode result =
        parse(
            WINDOWS
                ? configured.shell("cmd", List.of("/c", "echo abcdefghij"))
                : configured.shell("sh", List.of("-c", "echo abcdefghij")));

    assertThat(result.path("stdoutTruncated").asBoolean()).isTrue();
    assertThat(result.path("stdout").asText()).hasSizeLessThanOrEqualTo(8);
  }

  // ---------- 既有用例（语义不削弱） ----------

  @Test
  @DisplayName("shell 正常命令_返回标准输出")
  void shell_echoReturnsStdout() throws Exception {
    JsonNode result =
        parse(
            WINDOWS
                ? tools.shell("cmd", List.of("/c", "echo hi"))
                : tools.shell("echo", List.of("hi")));

    assertThat(result.path("exitCode").asInt()).isZero();
    assertThat(result.path("stdout").asText()).contains("hi");
    assertThat(result.path("terminationStatus").asText()).isEqualTo("EXITED");
  }

  @Test
  @DisplayName("shell 白名单外可执行文件_起进程前被拦")
  void shell_outsideWhitelistIsBlocked() {
    AtomicReference<SandboxAction> seen = new AtomicReference<>();
    ShellTools guarded =
        new ShellTools(
            action -> {
              seen.set(action);
              throw new SandboxViolationException("命令不在白名单");
            });

    // 用必然启动失败的可执行文件名：若没被拦下，拿到的会是启动失败（UncheckedIOException）而非 SandboxViolationException
    assertThrows(
        SandboxViolationException.class,
        () -> guarded.shell("definitely-not-a-real-binary-xyz", List.of()));

    assertEquals(ActionType.SHELL_COMMAND, seen.get().type());
    assertEquals("definitely-not-a-real-binary-xyz", seen.get().target());
  }

  @Test
  @DisplayName("shell 非零退出码_异常携带退出码与两路输出")
  void shell_nonZeroExitCarriesBothStreams() throws Exception {
    ToolFailureException ex =
        WINDOWS
            ? assertThrows(
                ToolFailureException.class,
                () -> tools.shell("cmd", List.of("/c", "echo boom 1>&2 & echo detail & exit 3")))
            : assertThrows(
                ToolFailureException.class,
                () -> tools.shell("sh", List.of("-c", "echo boom 1>&2; echo detail; exit 3")));

    assertThat(ex.isRetryable()).isFalse();
    assertThat(ex.getMessage()).contains("3").contains("boom").contains("detail");
    // 失败消息里带固定键 JSON，模型可直接解析出两路输出与终止状态。
    JsonNode payload = jsonIn(ex.getMessage());
    assertThat(payload.path("exitCode").asInt()).isEqualTo(3);
    assertThat(payload.path("stderr").asText()).contains("boom");
    assertThat(payload.path("stdout").asText()).contains("detail");
    assertThat(payload.path("terminationStatus").asText()).isEqualTo("EXITED");
  }

  @Test
  @DisplayName("shell 命令挂死_按超时终止并报失败")
  void shell_timeoutKillsProcess() throws Exception {
    ShellTools shortTimeout = new ShellTools(new PermissiveSandbox(), Duration.ofMillis(300));
    long start = System.nanoTime();

    ToolFailureException ex =
        WINDOWS
            ? assertThrows(
                ToolFailureException.class,
                () ->
                    shortTimeout.shell(
                        "cmd", List.of("/c", "echo before & ping -n 20 127.0.0.1 > nul")))
            : assertThrows(
                ToolFailureException.class, () -> shortTimeout.shell("sleep", List.of("5")));

    long elapsedMillis = (System.nanoTime() - start) / 1_000_000L;
    assertThat(ex.getMessage()).contains("超时");
    assertThat(elapsedMillis).isLessThan(4_000L);

    JsonNode payload = jsonIn(ex.getMessage());
    assertThat(payload.path("terminationStatus").asText()).isEqualTo("TIMED_OUT");
    assertThat(payload.path("exitCode").asInt()).isEqualTo(-1);
  }

  // ---------- T011 / US1：成败判据与两路诊断 ----------

  @Test
  @DisplayName("T011 退出码 0 且 stderr 有警告_仍算成功且 stderr 可见")
  void shell_exitZeroWithStderrWarningSucceeds() throws Exception {
    JsonNode result =
        parse(
            WINDOWS
                ? tools.shell("cmd", List.of("/c", "echo warn 1>&2 & exit 0"))
                : tools.shell("sh", List.of("-c", "echo warn >&2; exit 0")));

    assertThat(result.path("exitCode").asInt()).isZero();
    assertThat(result.path("stderr").asText()).contains("warn");
    assertThat(result.path("terminationStatus").asText()).isEqualTo("EXITED");
  }

  @Test
  @DisplayName("T011 非零退出且详情只写 stdout_失败信息里 stdout 不丢")
  void shell_nonZeroExitKeepsStdoutDetail() {
    ToolFailureException ex =
        WINDOWS
            ? assertThrows(
                ToolFailureException.class,
                () -> tools.shell("cmd", List.of("/c", "echo detail-on-stdout & exit 5")))
            : assertThrows(
                ToolFailureException.class,
                () -> tools.shell("sh", List.of("-c", "echo detail-on-stdout; exit 5")));

    assertThat(ex.getMessage()).contains("detail-on-stdout");
    JsonNode payload = jsonIn(ex.getMessage());
    assertThat(payload.path("exitCode").asInt()).isEqualTo(5);
    assertThat(payload.path("stdout").asText()).contains("detail-on-stdout");
    assertThat(payload.path("stderr").asText()).isEmpty();
  }

  @Test
  @DisplayName("T011 三种终止状态可区分：EXITED / TIMED_OUT / INTERRUPTED 各有独立取值")
  void shell_terminationStatusesAreDistinct() {
    String exited =
        WINDOWS ? tools.shell("cmd", List.of("/c", "exit 0")) : tools.shell("echo", List.of("ok"));
    assertThat(parse(exited).path("terminationStatus").asText()).isEqualTo("EXITED");

    ShellTools shortTimeout = new ShellTools(new PermissiveSandbox(), Duration.ofMillis(250));
    // 三元表达式不是语句表达式，不能直接做 void 兼容 lambda 体，故先落成数组再传参。
    String[] hanging = hangingCommand();
    ToolFailureException timedOut =
        assertThrows(
            ToolFailureException.class, () -> shortTimeout.shell(hanging[0], argsOf(hanging)));
    assertThat(jsonIn(timedOut.getMessage()).path("terminationStatus").asText())
        .isEqualTo("TIMED_OUT");

    // 中断：在当前线程上先置中断位，waitFor 会立刻抛 InterruptedException 并恢复正常的中断语义。
    ShellTools slow = new ShellTools(new PermissiveSandbox(), Duration.ofSeconds(20));
    try {
      Thread.currentThread().interrupt();
      ToolFailureException interrupted =
          assertThrows(ToolFailureException.class, () -> slow.shell(hanging[0], argsOf(hanging)));
      assertThat(jsonIn(interrupted.getMessage()).path("terminationStatus").asText())
          .isEqualTo("INTERRUPTED");
      assertThat(Thread.currentThread().isInterrupted()).as("中断位必须被恢复").isTrue();
    } finally {
      // 清掉中断位，避免污染后续用例。
      Thread.interrupted();
    }
  }

  // ---------- T012 / US2：有界采集 ----------

  @Test
  @DisplayName("T012 双路大输出_命令正常结束、保留量有界、首尾都在、截断标记只落超限通道")
  void shell_largeOutputIsBoundedOnBothStreams() throws Exception {
    int limit = 512;
    ShellTools bounded =
        new ShellTools(new PermissiveSandbox(), Duration.ofSeconds(30), limit, limit);

    JsonNode result = parse(bounded.shell(bigOutputCommand()[0], argsOf(bigOutputCommand())));

    assertThat(result.path("terminationStatus").asText()).isEqualTo("EXITED");
    assertThat(result.path("exitCode").asInt()).isZero();
    assertThat(result.path("stdoutTruncated").asBoolean()).isTrue();
    assertThat(result.path("stderrTruncated").asBoolean()).isTrue();

    // 上限是字节级：头部一半 + 尾部一半，两段拼接后不超上限（GBK/UTF-8 多字节字符替换只会更短）。
    assertThat(result.path("stdout").asText().length()).isLessThanOrEqualTo(limit);
    assertThat(result.path("stderr").asText().length()).isLessThanOrEqualTo(limit);

    // FR-005：末尾诊断可见——最后一行必须在，首行也必须在，中间被丢掉。
    String stdout = result.path("stdout").asText();
    assertThat(stdout).contains("o1");
    assertThat(stdout).contains("o" + BIG_OUTPUT_LINES);
    String stderr = result.path("stderr").asText();
    assertThat(stderr).contains("e1");
    assertThat(stderr).contains("e" + BIG_OUTPUT_LINES);
    assertThat(stdout).doesNotContain("o200");
  }

  @Test
  @DisplayName("T012 只有一路超限_截断标记不得落在未超限的一路")
  void shell_truncationFlagIsPerChannel() throws Exception {
    int limit = 512;
    ShellTools bounded =
        new ShellTools(new PermissiveSandbox(), Duration.ofSeconds(30), limit, limit);

    String[] command = bigOutputCommand();
    // stdout 灌满、stderr 只写一行：只有 stdout 该标截断。
    String[] stdoutOnly =
        WINDOWS
            ? new String[] {"cmd", "/c", "for /L %i in (1,1," + BIG_OUTPUT_LINES + ") do @echo o%i"}
            : new String[] {
              "sh",
              "-c",
              "i=1; while [ $i -le " + BIG_OUTPUT_LINES + " ]; do echo o$i; i=$((i+1)); done"
            };
    JsonNode stdoutHeavy = parse(bounded.shell(stdoutOnly[0], argsOf(stdoutOnly)));
    assertThat(stdoutHeavy.path("stdoutTruncated").asBoolean()).isTrue();
    assertThat(stdoutHeavy.path("stderrTruncated").asBoolean()).isFalse();

    // 反向：stderr 灌满、stdout 只写一行。
    String[] stderrOnly =
        WINDOWS
            ? new String[] {
              "cmd", "/c", "for /L %i in (1,1," + BIG_OUTPUT_LINES + ") do @echo e%i 1>&2"
            }
            : new String[] {
              "sh",
              "-c",
              "i=1; while [ $i -le " + BIG_OUTPUT_LINES + " ]; do echo e$i >&2; i=$((i+1)); done"
            };
    JsonNode stderrHeavy = parse(bounded.shell(stderrOnly[0], argsOf(stderrOnly)));
    assertThat(stderrHeavy.path("stdoutTruncated").asBoolean()).isFalse();
    assertThat(stderrHeavy.path("stderrTruncated").asBoolean()).isTrue();

    // 两路都没到上限：一个标记都不许有。
    JsonNode small = parse(tools.shell(command[0], argsOf(command)));
    assertThat(small.path("stdoutTruncated").asBoolean())
        .as("默认上限 64 KiB 下，400 行输出不应被截断")
        .isFalse();
    assertThat(small.path("stderrTruncated").asBoolean()).isFalse();
  }

  @Test
  @DisplayName("T012 超限期间管道仍被排空_命令不因写阻塞被误判超时")
  void shell_largeOutputStillDrainsSoProcessDoesNotBlock() {
    // 上限压到极小（2 字节 = 头 1 + 尾 1），若「超限即停读」则进程写满管道后必然卡住、被 3 秒超时误杀。
    ShellTools tinyLimits = new ShellTools(new PermissiveSandbox(), Duration.ofSeconds(3), 2, 2);

    JsonNode result =
        parse(
            WINDOWS
                ? tinyLimits.shell("cmd", List.of("/c", "for /L %i in (1,1,400) do @echo o%i"))
                : tinyLimits.shell(
                    "sh",
                    List.of("-c", "i=1; while [ $i -le 400 ]; do echo o$i; i=$((i+1)); done")));

    assertThat(result.path("terminationStatus").asText()).isEqualTo("EXITED");
    assertThat(result.path("exitCode").asInt()).isZero();
    assertThat(result.path("stdoutTruncated").asBoolean()).isTrue();
  }

  // ---------- T013 / US3：统一截止时间 ----------

  @Test
  @DisplayName("T013 超时命令_预算内返回 TIMED_OUT 且保留已收集输出")
  void shell_timeoutKeepsCollectedOutput() {
    ShellTools shortTimeout = new ShellTools(new PermissiveSandbox(), Duration.ofMillis(400));
    long start = System.nanoTime();

    String[] command =
        WINDOWS
            ? new String[] {"cmd", "/c", "echo before-timeout & ping -n 20 127.0.0.1 > nul"}
            : new String[] {"sh", "-c", "echo before-timeout; sleep 10"};
    ToolFailureException ex =
        assertThrows(
            ToolFailureException.class, () -> shortTimeout.shell(command[0], argsOf(command)));

    long elapsedMillis = (System.nanoTime() - start) / 1_000_000L;
    assertThat(elapsedMillis).isLessThan(4_000L);
    JsonNode payload = jsonIn(ex.getMessage());
    assertThat(payload.path("terminationStatus").asText()).isEqualTo("TIMED_OUT");
    assertThat(payload.path("stdout").asText()).contains("before-timeout");
  }

  @Test
  @DisplayName("T013 命令已退出但管道仍被攥着_在预算内返回而不是无界等待")
  void shell_exitedButPipeHeldReturnsWithinBudget() {
    long budgetMillis = 800;
    long killGraceMillis = ShellTools.KILL_GRACE.toMillis();
    ShellTools scoped = new ShellTools(new PermissiveSandbox(), Duration.ofMillis(budgetMillis));

    // 夹具的关键点：**父进程在预算内退出，但管道写端仍被另一个进程持有**。
    //   Unix：`sh -c "echo exited; exec sleep 30"` —— echo 之后 sh 把自己换成 sleep，
    //         PID 不变、管道写端一直开着。进程直到 30 秒才「结束」，故 waitFor(800ms) 必然超时。
    //   Windows：`cmd /c "start /b ping -n 30 127.0.0.1 & exit"` —— cmd 立即退出，
    //         但 ping 继承 stdout、把管道撑着。
    //
    // 为什么不用 `sh -c "sleep 30 & echo exited"`：那个写法在 Linux 上**测不到无界等待**。
    // `sleep 30 &` 是 sh 的异步子任务，父 shell 退出后 JDK 的 ProcessPipeInputStream 会在
    // 读线程里走 processExited() → processExited drain → EOF，stdout 于预算内就返回，
    // 命令看起来正常完成（CI 的 ubuntu-latest 就是这么判这条用例失败的）。
    // 用 exec 让长命进程**本身就是**被等待的那个进程，超时才真正落在这条路径上。
    String[] command =
        WINDOWS
            ? new String[] {"cmd", "/c", "echo exited & start /b ping -n 30 127.0.0.1 & exit"}
            : new String[] {"sh", "-c", "echo exited; exec sleep 30"};

    long start = System.nanoTime();
    ToolFailureException ex =
        assertThrows(ToolFailureException.class, () -> scoped.shell(command[0], argsOf(command)));
    long elapsedMillis = (System.nanoTime() - start) / 1_000_000L;

    // 预算 + 一次有界清理宽限，再加 3 秒余量给慢机器；关键断言是「远小于 30 秒」。
    assertThat(elapsedMillis)
        .as("必须在预算内返回，不得等到攥管道的子进程自然结束")
        .isLessThan(budgetMillis + killGraceMillis + 3_000L);
    JsonNode payload = jsonIn(ex.getMessage());
    assertThat(payload.path("terminationStatus").asText()).isEqualTo("TIMED_OUT");
    // FR-009：超时必须保留已收集的输出——echo 的那一行在 killTree 之前就已进入管道。
    assertThat(payload.path("stdout").asText()).contains("exited");
  }

  @Test
  @DisplayName("T012 有界读取的边界：恰好等于上限不算截断，超一字节才算，且保留首尾两段")
  void drain_truncationBoundaryIsExact() throws Exception {
    // 直接测有界读取本身：纯字节流，与 OS / 编码无关，能把「恰好填满」与「真的丢了字节」钉死。
    int limit = 10;
    byte[] exact = "0123456789".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    ShellTools.Captured atLimit = ShellTools.drain(new java.io.ByteArrayInputStream(exact), limit);
    assertThat(atLimit.truncated()).as("恰好等于上限时一个字节都没丢").isFalse();
    assertThat(atLimit.text()).isEqualTo("0123456789");

    byte[] over = "0123456789A".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    ShellTools.Captured beyond = ShellTools.drain(new java.io.ByteArrayInputStream(over), limit);
    assertThat(beyond.truncated()).isTrue();
    // 头 5 字节 + 尾 5 字节：开头与结尾都在，中间那个被丢掉。
    assertThat(beyond.text()).isEqualTo("01234" + "6789A");
  }

  // ---------- T014：注解管道上的端到端形状 ----------

  @Test
  @DisplayName("T014 @Tool 注解管道_成功仍是固定键 JSON，失败是 success=false 且带两路诊断")
  void annotationPipeline_keepsStructuredResult() throws Exception {
    ToolRegistry registry = new ToolRegistry();
    registry.registerAnnotated(tools);

    ToolResult ok =
        registry.find("shell").execute(MAPPER.readTree(commandJson("echo pipeline-ok", List.of())));
    assertThat(ok.success()).isTrue();
    assertThat(parse(ok.content()).path("stdout").asText()).contains("pipeline-ok");

    ToolResult failed =
        registry.find("shell").execute(MAPPER.readTree(commandJson("exit 7", List.of())));
    assertThat(failed.success()).isFalse();
    assertThat(failed.retryable()).isFalse();
    assertThat(failed.errorMessage()).contains("7");
  }

  // ---------- 内部 ----------

  /** 把「命令 → argv」折成 shell 工具的入参 JSON（Windows 走 cmd /c，其余走 sh -c）。 */
  private static String commandJson(String script, List<String> extra) {
    List<String> args = new java.util.ArrayList<>();
    if (WINDOWS) {
      args.add("cmd");
      args.add("/c");
    } else {
      args.add("sh");
      args.add("-c");
    }
    args.add(script);
    args.addAll(extra);
    StringBuilder json =
        new StringBuilder("{\"executable\":\"").append(args.get(0)).append("\",\"arguments\":[");
    for (int i = 1; i < args.size(); i++) {
      if (i > 1) {
        json.append(',');
      }
      json.append('"').append(args.get(i).replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
    }
    return json.append("]}").toString();
  }

  /** 失败消息是「一行人话 + 换行 + 结果 JSON」，从第一个 '{' 起解析；成功返回值本身就是 JSON。 */
  private static JsonNode jsonIn(String message) {
    int start = message.indexOf('{');
    assertThat(start).as("失败消息里应带结果 JSON: %s", message).isGreaterThanOrEqualTo(0);
    return parse(message.substring(start));
  }

  private static JsonNode parse(String json) {
    try {
      return MAPPER.readTree(json);
    } catch (Exception e) {
      throw new AssertionError("返回值不是合法 JSON: " + json, e);
    }
  }

  /** bigOutputCommand() 的第二项（参数部分）。 */
  private static List<String> argsOf(String[] command) {
    return List.of(command).subList(1, command.length);
  }

  /** 一条不会自己结束的命令（各平台原生工具），用于超时 / 中断两条路径。 */
  private static String[] hangingCommand() {
    return WINDOWS
        ? new String[] {"cmd", "/c", "ping -n 20 127.0.0.1 > nul"}
        : new String[] {"sleep", "5"};
  }

  private static String[] bigOutputCommand() {
    return WINDOWS
        ? new String[] {
          "cmd", "/c", "for /L %i in (1,1," + BIG_OUTPUT_LINES + ") do @(echo o%i& echo e%i 1>&2)"
        }
        : new String[] {
          "sh",
          "-c",
          "i=1; while [ $i -le "
              + BIG_OUTPUT_LINES
              + " ]; do echo o$i; echo e$i >&2; i=$((i+1)); done"
        };
  }
}
