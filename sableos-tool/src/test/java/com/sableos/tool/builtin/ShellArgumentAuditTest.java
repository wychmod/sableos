package com.sableos.tool.builtin;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.tool.ToolExecutionMode;
import com.sableos.core.tool.ToolExecutor;
import com.sableos.core.tool.ToolInvocationAuditEntry;
import com.sableos.core.tool.ToolInvocationAuditor;
import com.sableos.core.tool.ToolResult;
import com.sableos.tool.ToolRegistry;
import com.sableos.tool.sandbox.ShellArgumentGuard;
import com.sableos.tool.sandbox.ShellArgumentPolicy;
import com.sableos.tool.sandbox.WhitelistPolicy;
import com.sableos.tool.sandbox.WhitelistSandbox;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 043 端到端（工具 → 执行器 → 审计）：同一个可执行文件在**同一条执行链**上落出两种可区分的审计。
 *
 * <p>这是待办第二条验收的直证：
 *
 * <ul>
 *   <li>参数策略拒绝 → {@code execution_mode=DENIED}，失败消息里没有 {@code exitCode}（进程没启动）；
 *   <li>策略放行、进程真退出且码非零 → {@code execution_mode=REAL}，失败消息里带真实 {@code exitCode}。
 * </ul>
 *
 * <p>「子进程是否启动」的独立计数在 {@link ShellToolsLaunchTest}；本类核对的是<b>审计口径</b>能区分两种情况。 退出码夹具用临时脚本而不是内联 Shell
 * 语法——内联写法在 Windows 上要求 {@code /c}、在 Unix 上要求 {@code -c}， 两者对「首个非选项 token
 * 是子命令」的判定形态不同，会让断言变成平台分支而不是策略断言。
 */
class ShellArgumentAuditTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String SESSION = "s-1";
  private static final boolean WINDOWS =
      System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");

  /** 各平台「执行一个脚本文件」的 argv 前缀：Unix 直接跑脚本路径，Windows 必须经 {@code cmd /c}。 */
  private static final List<String> SCRIPT_PREFIX = WINDOWS ? List.of("/c") : List.of();

  private static final String BINARY = WINDOWS ? "cmd" : "sh";

  @Test
  @DisplayName("同一可执行文件：参数未获准落 DENIED 且无 exitCode，获准后真实非零退出落 REAL 且带 exitCode")
  void auditDistinguishesDenialFromRealNonZeroExit(@TempDir Path dir) throws Exception {
    Path script = script(dir, 3);
    List<String> allowed = scriptArgv(script);
    ShellArgumentPolicy policy = policy(allowed.get(0));

    RecordingAuditor auditor = new RecordingAuditor();
    ToolExecutor executor = executor(policy, auditor);

    // ① 未获准参数：DENIED，失败消息里没有 exitCode。
    ToolResult denied =
        executor.execute(SESSION, new ToolCallRequest("c-1", "shell", json(List.of("nope"))));
    assertThat(denied.success()).isFalse();
    assertThat(denied.errorMessage()).contains("[DENIED:ARGUMENT_POLICY]");
    assertThat(denied.errorMessage()).doesNotContain("exitCode");

    // ② 获准参数、进程退出码非零：REAL，失败消息里带真实 exitCode。
    ToolResult executed =
        executor.execute(SESSION, new ToolCallRequest("c-2", "shell", json(allowed)));
    assertThat(executed.success()).isFalse();
    assertThat(parse(executed.errorMessage()).path("exitCode").asInt()).isEqualTo(3);

    assertThat(auditor.entries).hasSize(2);
    ToolInvocationAuditEntry first = auditor.entries.get(0);
    assertThat(first.executionMode()).isEqualTo(ToolExecutionMode.DENIED);
    assertThat(first.errorMessage()).contains("[DENIED:ARGUMENT_POLICY]");

    ToolInvocationAuditEntry second = auditor.entries.get(1);
    assertThat(second.executionMode()).isEqualTo(ToolExecutionMode.REAL);
    assertThat(second.errorMessage()).contains("exitCode");
  }

  @Test
  @DisplayName("获准参数且退出码 0：REAL + success=true（参数策略不改写成败判据）")
  void allowedAndSucceeding_staysRealSuccess(@TempDir Path dir) throws Exception {
    Path script = script(dir, 0);
    List<String> allowed = scriptArgv(script);
    RecordingAuditor auditor = new RecordingAuditor();
    ToolExecutor executor = executor(policy(allowed.get(0)), auditor);

    ToolResult result =
        executor.execute(SESSION, new ToolCallRequest("c-1", "shell", json(allowed)));

    assertThat(result.success()).isTrue();
    JsonNode payload = parse(result.content());
    assertThat(payload.path("exitCode").asInt()).isZero();
    assertThat(payload.path("terminationStatus").asText()).isEqualTo("EXITED");
    assertThat(auditor.entries)
        .singleElement()
        .satisfies(
            entry -> {
              assertThat(entry.executionMode()).isEqualTo(ToolExecutionMode.REAL);
              assertThat(entry.success()).isTrue();
              assertThat(entry.resultJson()).contains("exitCode");
            });
  }

  // ---------- 夹具 ----------

  /** 只登记 {@code allowedSubCommand} 一份规则；argv 之后允许位置参数（脚本路径就在那里）。 */
  private static ShellArgumentPolicy policy(String allowedSubCommand) {
    return ShellArgumentPolicy.of(
        Map.of(
            BINARY,
            new ShellArgumentPolicy.ExecutableRule(
                List.of(),
                List.of(),
                List.of(),
                Map.of(
                    allowedSubCommand, new ShellArgumentPolicy.SubCommandRule(List.of(), true)))));
  }

  /** 与生产装配同构：真实 WhitelistSandbox（程序白名单 = 该可执行文件）+ 参数策略。 */
  private static ToolExecutor executor(ShellArgumentPolicy policy, RecordingAuditor auditor) {
    WhitelistSandbox sandbox =
        WhitelistSandbox.withPolicy(
            new WhitelistPolicy(List.of(), java.util.Set.of(BINARY), List.of()));
    sandbox.installShellArguments(policy);
    ToolRegistry registry = new ToolRegistry();
    registry.registerAnnotated(new ShellTools(sandbox));
    return new ToolExecutor(
        registry,
        auditor,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        new ShellArgumentGuard(policy));
  }

  /** 写一个只返回固定退出码的脚本；Windows 用 {@code .cmd}，其余用 {@code .sh}。 */
  private static Path script(Path dir, int exitCode) throws IOException {
    Path script = dir.resolve(WINDOWS ? "exit-" + exitCode + ".cmd" : "exit-" + exitCode + ".sh");
    String body = WINDOWS ? "@exit /b " + exitCode + "\r\n" : "#!/bin/sh\nexit " + exitCode + "\n";
    Files.writeString(script, body);
    return script;
  }

  /** 执行脚本的完整 argv（首元素即子命令）。 */
  private static List<String> scriptArgv(Path script) {
    List<String> argv = new ArrayList<>(SCRIPT_PREFIX);
    argv.add(script.toAbsolutePath().toString());
    return argv;
  }

  private static String json(List<String> argv) {
    StringBuilder builder =
        new StringBuilder("{\"executable\":\"").append(BINARY).append("\",\"arguments\":[");
    for (int index = 0; index < argv.size(); index++) {
      if (index > 0) {
        builder.append(',');
      }
      builder.append('"').append(escape(argv.get(index))).append('"');
    }
    return builder.append("]}").toString();
  }

  private static String escape(String value) {
    return value.replace("\\", "\\\\").replace("\"", "\\\"");
  }

  private static JsonNode parse(String message) throws Exception {
    int start = message.indexOf('{');
    assertThat(start).as("消息里应带结果 JSON: %s", message).isGreaterThanOrEqualTo(0);
    return MAPPER.readTree(message.substring(start));
  }

  private static final class RecordingAuditor implements ToolInvocationAuditor {

    private final List<ToolInvocationAuditEntry> entries = new ArrayList<>();

    @Override
    public void record(
        String sessionId,
        String toolName,
        String inputJson,
        String resultJson,
        boolean success,
        String errorMessage,
        long durationMs) {
      throw new AssertionError("应走十参契约");
    }

    @Override
    public void record(ToolInvocationAuditEntry entry) {
      entries.add(entry);
    }
  }
}
