package com.sableos.cli.command;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.cli.SableOsRuntime;
import com.sableos.cli.eval.EvalJsonCodec;
import com.sableos.cli.eval.EvalTextReporter;
import com.sableos.core.eval.EvalComparator;
import com.sableos.core.eval.EvalComparison;
import com.sableos.core.eval.EvalExitCode;
import com.sableos.core.eval.EvalRunPlan;
import com.sableos.core.eval.EvalRunner;
import com.sableos.core.eval.EvalSuite;
import com.sableos.core.eval.EvalSuiteException;
import com.sableos.core.eval.EvalSuiteLoader;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.concurrent.Callable;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/**
 * {@code sableos eval}：跑一遍固定题库并与基准报告对照（059 FR-017 / FR-018）。
 *
 * <p><b>重命令</b>：评测要真实 provider 与 JPA 审计，所以和 {@code run} 一样自启动 Spring。参数与题库校验在启动 Spring
 * **之前**完成：题库解析错误、参数错误都以 {@link EvalExitCode#INPUT_ERROR} 退出，零运行、零审计。
 *
 * <p><b>退出码自成一套</b>：全部通过 {@code 0}；有判定失败 {@code 1}；有环境故障 {@code 2}；参数/题库错误 {@code 3}。 详见 {@link
 * EvalExitCode} 与 spec 的 Clarifications——{@code 2} 与 {@code sableos run} 的「输入不合法」不是同一含义。
 */
@Command(name = "eval", description = "执行固定题库评测并与基准报告对照", mixinStandardHelpOptions = true)
public class EvalCommand implements Callable<Integer> {

  /** 与 {@code RunCommand}/{@code SingleRunOutputWriter} 共用的日志方向开关：stdout 只承载机器可读报告。 */
  static final String LOG_TARGET_PROPERTY = "SABLEOS_LOG_TARGET";

  static final String UNATTENDED_PROPERTY = "sableos.interaction.unattended";

  /** {@code --output} 的 JSON 取值。 */
  private static final String OUTPUT_JSON = "json";

  /** {@code --output} 的文本取值（缺省）。 */
  private static final String OUTPUT_TEXT = "text";

  /** ASCII 大小写偏移（{@code 'a' - 'A'}）。 */
  private static final int ASCII_CASE_OFFSET = 'a' - 'A';

  @Option(
      names = {"-s", "--suite"},
      required = true,
      description = "题库文件路径（相对当前工作目录解析）")
  String suite;

  @Option(names = "--baseline", description = "基准报告 JSON（上一次 --out 的产物）；提供后输出对照节")
  String baseline;

  @Option(
      names = {"-o", "--out"},
      description = "报告输出文件；缺省只输出到 stdout")
  String out;

  @Option(
      names = {"-a", "--agent"},
      description = "评测 Agent 名；缺省取 sableos.eval.agent")
  String agent;

  @Option(
      names = "--output",
      defaultValue = "text",
      description = "报告输出模式：text（人读摘要到 stderr）| json（JSON 报告到 stdout）")
  String output;

  @Option(names = "--concurrency", description = "并发题数（1..8）；缺省取 sableos.eval.concurrency")
  Integer concurrency;

  private final EvalSuiteLoader loader;
  private final EvalExecutor executor;

  /** 生产构造：题库从磁盘读、执行器起 Spring。 */
  public EvalCommand() {
    this(new EvalSuiteLoader(), null);
  }

  EvalCommand(EvalSuiteLoader loader, EvalExecutor executor) {
    this.loader = loader == null ? new EvalSuiteLoader() : loader;
    this.executor = executor;
  }

  /** 可替换的执行口（测试注入脚本化实现，避免起 Spring）。 */
  @FunctionalInterface
  interface EvalExecutor {
    EvalExecution execute(EvalSuite suite, String agent, Integer concurrency) throws IOException;
  }

  /** 执行结果：报告 + 可选基准（基准本身由执行口负责读入，便于测试完全脱离磁盘）。 */
  record EvalExecution(
      com.sableos.core.eval.EvalReport report, com.sableos.core.eval.EvalReport baseline) {}

  @Override
  public Integer call() {
    PrintStream stderr = System.err;
    Integer argumentError = validateArguments(stderr);
    if (argumentError != null) {
      return argumentError;
    }
    EvalSuite parsed;
    try {
      parsed = loader.load(Path.of(suite));
    } catch (EvalSuiteException invalid) {
      return inputError(stderr, "题库错误", invalid.getMessage());
    }
    Path resolvedOut = blankToNull(out) == null ? null : Path.of(out);
    Path resolvedBaseline = blankToNull(baseline) == null ? null : Path.of(baseline);
    if (resolvedBaseline != null && !Files.isRegularFile(resolvedBaseline)) {
      stderr.println("sableos eval: 参数错误 - 基准报告不存在：" + resolvedBaseline);
      return EvalExitCode.INPUT_ERROR.code();
    }

    EvalExecution execution;
    try {
      execution = execute(parsed, resolvedBaseline);
    } catch (EvalSuiteException invalid) {
      return inputError(stderr, "题库错误", invalid.getMessage());
    } catch (IOException ioFailure) {
      return inputError(stderr, "读写错误", ioFailure.getMessage());
    } catch (RuntimeException failure) {
      stderr.println("sableos eval: 执行失败 - " + sanitize(failure.getMessage()));
      return EvalExitCode.HAS_ERROR.code();
    }

    com.sableos.core.eval.EvalReport report = execution.report();
    EvalComparison comparison =
        execution.baseline() == null ? null : EvalComparator.compare(execution.baseline(), report);
    try {
      writeOutputs(report, resolvedOut);
    } catch (IOException writeFailure) {
      stderr.println("sableos eval: 报告写入失败 - " + sanitize(writeFailure.getMessage()));
      return EvalExitCode.HAS_ERROR.code();
    }
    EvalTextReporter.print(report, comparison, stderr);
    if (resolvedOut != null) {
      stderr.println("报告已写入：" + resolvedOut.toAbsolutePath().normalize());
    }
    return EvalExitCode.from(report).code();
  }

  /** 参数级校验（零运行、零审计）。返回非 null 即表示应以该退出码结束。 */
  private Integer validateArguments(PrintStream stderr) {
    if (!isValidOutput(output)) {
      stderr.println("sableos eval: 参数错误 - --output 只能是 text 或 json，实际为 " + output);
      return EvalExitCode.INPUT_ERROR.code();
    }
    if (concurrency != null && isOutOfRange(concurrency)) {
      stderr.println(
          "sableos eval: 参数错误 - --concurrency 必须在 1.." + EvalRunPlan.MAX_CONCURRENCY + " 之间");
      return EvalExitCode.INPUT_ERROR.code();
    }
    return null;
  }

  /** 并发度是否越界（拆成独立方法：P3C 的 {@code AvoidComplexConditionRule} 不认多运算符的复合条件）。 */
  private static boolean isOutOfRange(int value) {
    return value < 1 || value > EvalRunPlan.MAX_CONCURRENCY;
  }

  /** 执行一次评测，并把 stdout 暂时改道到 stderr（stdout 只留给 JSON 报告）。 */
  private EvalExecution execute(EvalSuite parsed, Path resolvedBaseline) throws IOException {
    String previousLogTarget = System.getProperty(LOG_TARGET_PROPERTY);
    String previousUnattended = System.getProperty(UNATTENDED_PROPERTY);
    PrintStream previousOut = System.out;
    try {
      System.setProperty(LOG_TARGET_PROPERTY, "System.err");
      System.setProperty(UNATTENDED_PROPERTY, "true");
      System.setOut(System.err);
      EvalExecutor runtime = executor == null ? this::runSpring : executor;
      EvalExecution execution = runtime.execute(parsed, agent, concurrency);
      if (resolvedBaseline != null && execution.baseline() == null) {
        return new EvalExecution(execution.report(), EvalJsonCodec.read(resolvedBaseline));
      }
      return execution;
    } finally {
      System.setOut(previousOut);
      restoreProperty(LOG_TARGET_PROPERTY, previousLogTarget);
      restoreProperty(UNATTENDED_PROPERTY, previousUnattended);
    }
  }

  /** 落盘（{@code --out}）与 stdout JSON（{@code --output json}）。 */
  private void writeOutputs(com.sableos.core.eval.EvalReport report, Path resolvedOut)
      throws IOException {
    if (resolvedOut != null) {
      EvalJsonCodec.write(report, resolvedOut);
    }
    if (isJsonOutput()) {
      new PrintStream(System.out, true, StandardCharsets.UTF_8)
          .println(
              new ObjectMapper()
                  .writerWithDefaultPrettyPrinter()
                  .writeValueAsString(EvalJsonCodec.toNode(report)));
    }
  }

  private static Integer inputError(PrintStream stderr, String kind, String message) {
    stderr.println("sableos eval: " + kind + " - " + sanitize(message));
    return EvalExitCode.INPUT_ERROR.code();
  }

  private boolean isJsonOutput() {
    return equalsAsciiIgnoreCase(output, OUTPUT_JSON);
  }

  /** 取第一个非空白值；全空白返回空串（调用方据此判「未指定」）。 */
  private static String firstNonBlank(String first, String second) {
    if (first != null && !first.isBlank()) {
      return first;
    }
    return second == null ? "" : second.trim();
  }

  /**
   * 仅折叠 ASCII 大小写后比较。
   *
   * <p>{@code --output} 只接受 {@code text} / {@code json} 两个 ASCII 字面量，用 {@code equalsIgnoreCase} 会让
   * SpotBugs 报 {@code IMPROPER_UNICODE}（Unicode 大小写映射可能把全角字符折成 ASCII）；手写 ASCII 折叠既没有这个问题，
   * 也把「大小写不敏感」的范围收窄到字母表本身。
   */
  private static boolean equalsAsciiIgnoreCase(String value, String expected) {
    if (value == null || value.length() != expected.length()) {
      return false;
    }
    for (int index = 0; index < value.length(); index++) {
      if (asciiLower(value.charAt(index)) != asciiLower(expected.charAt(index))) {
        return false;
      }
    }
    return true;
  }

  private static char asciiLower(char value) {
    return value >= 'A' && value <= 'Z' ? (char) (value + ASCII_CASE_OFFSET) : value;
  }

  private static String blankToNull(String value) {
    return value == null || value.isBlank() ? null : value;
  }

  private EvalExecution runSpring(EvalSuite suite, String agentName, Integer concurrencyValue)
      throws IOException {
    Path baselinePath = baseline == null || baseline.isBlank() ? null : Path.of(baseline);
    try (ConfigurableApplicationContext context =
        new SpringApplicationBuilder(SableOsRuntime.class)
            .web(WebApplicationType.NONE)
            .bannerMode(Banner.Mode.OFF)
            .logStartupInfo(false)
            .registerShutdownHook(false)
            .properties(UNATTENDED_PROPERTY + "=true")
            .run()) {
      EvalRunner runner = context.getBean(EvalRunner.class);
      // cli 不依赖 boot：属性经环境读取（与 EvalProperties 绑定同源），避免为了两个标量引入模块环。
      String configuredAgent = context.getEnvironment().getProperty("sableos.eval.agent", "");
      String resolvedAgent = firstNonBlank(agentName, configuredAgent);
      if (resolvedAgent.isEmpty()) {
        throw new EvalSuiteException(null, "agent", "未指定评测 Agent（--agent 或 sableos.eval.agent）");
      }
      Integer configuredConcurrency =
          context.getEnvironment().getProperty("sableos.eval.concurrency", Integer.class, 1);
      int resolvedConcurrency = concurrencyValue == null ? configuredConcurrency : concurrencyValue;
      EvalRunPlan plan =
          new EvalRunPlan(
              suite,
              resolvedAgent,
              resolvedConcurrency,
              System.getProperty("user.dir"),
              System.getProperty("user.name", "eval-operator"),
              Instant.now());
      com.sableos.core.eval.EvalReport report = runner.run(plan);
      com.sableos.core.eval.EvalReport baselineReport =
          baselinePath == null ? null : EvalJsonCodec.read(baselinePath);
      return new EvalExecution(report, baselineReport);
    }
  }

  private static boolean isValidOutput(String value) {
    return equalsAsciiIgnoreCase(value, OUTPUT_TEXT) || equalsAsciiIgnoreCase(value, OUTPUT_JSON);
  }

  private static void restoreProperty(String key, String previous) {
    if (previous == null) {
      System.clearProperty(key);
    } else {
      System.setProperty(key, previous);
    }
  }

  private static String sanitize(String value) {
    return value == null ? "" : value.replaceAll("[\r\n]", "_");
  }
}
