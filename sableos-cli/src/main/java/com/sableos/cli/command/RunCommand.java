package com.sableos.cli.command;

import com.sableos.cli.SableOsRuntime;
import com.sableos.cli.run.RunCostTextRenderer;
import com.sableos.cli.run.SingleRunOutputWriter;
import com.sableos.cli.run.SingleRunShutdownHook;
import com.sableos.core.interaction.SessionBusyException;
import com.sableos.core.run.CancellationToken;
import com.sableos.core.run.RunEvent;
import com.sableos.core.run.SingleRunError;
import com.sableos.core.run.SingleRunExitCode;
import com.sableos.core.run.SingleRunOutput;
import com.sableos.core.run.SingleRunOutputFormat;
import com.sableos.core.run.SingleRunRequest;
import com.sableos.core.run.SingleRunService;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.skill.SkillSelection;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/** {@code sableos run}：非交互单次执行入口，stdout 只承载机器可读正文。 */
@Command(name = "run", description = "非交互执行一次 Agent 并返回可解析结果", mixinStandardHelpOptions = true)
public class RunCommand implements Callable<Integer> {

  static final String LOG_TARGET_PROPERTY = "SABLEOS_LOG_TARGET";
  static final String UNATTENDED_PROPERTY = "sableos.interaction.unattended";

  /** 035：撞满轮数的终态原因，与 {@code RunStopReason.MAX_ITERATIONS} 同值。 */
  static final String MAX_ITERATIONS_REASON = "MAX_ITERATIONS";

  private static final SensitiveDataSanitizer SANITIZER = new SensitiveDataSanitizer(List.of());

  @Option(
      names = {"-a", "--agent"},
      description = "目标 Agent（Profile 名）")
  String agent;

  @Option(
      names = {"-m", "--message"},
      description = "单次执行输入文本")
  String message;

  @Option(names = "--stdin", description = "从标准输入读取输入（与 --message 互斥）")
  boolean stdin;

  @Option(
      names = "--resume",
      paramLabel = "<runId>",
      description = "恢复被中断的运行（与 --message / --stdin / --session 互斥；Agent 名取自原运行）")
  String resumeRunId;

  @Option(
      names = {"-o", "--output"},
      defaultValue = "text",
      description = "输出模式：text | json | jsonl | json2 | jsonl2")
  String output;

  /**
   * 056：v2 格式下把「部分完成」映射为退出码 3。
   *
   * <p>只与 {@code json2} / {@code jsonl2} 同用；与旧格式同用时阶段 A 拒绝（退出码 2），避免旧退出码契约被隐性改变。
   */
  @Option(names = "--exit-on-partial", description = "json2 / jsonl2 下部分完成（轮数上限、连续失败）返回退出码 3")
  boolean exitOnPartial;

  @Option(
      names = {"-t", "--timeout"},
      description = "总执行预算（秒）；缺省取 sableos.cli.run.default-timeout")
  Integer timeoutSeconds;

  @Option(
      names = {"-s", "--session"},
      description = "复用既有会话；不存在或 Agent 不匹配则拒绝")
  String sessionId;

  /**
   * 055：估算本次运行费用。
   *
   * <p>用 {@code Boolean} 而不是 {@code boolean}：未指定时跟随部署默认 {@code sableos.run.cost.enabled}； {@code
   * --cost} / {@code --no-cost} 显式覆盖。费用只写 stderr，stdout 契约不变。
   */
  @Option(
      names = "--cost",
      negatable = true,
      description = "按 llm_calls 用量与配置单价估算本次运行费用（只写 stderr）")
  Boolean cost;

  /** 051：本轮点名的已绑定 Skill（可重复或用逗号分隔）；与 --resume 互斥。 */
  @Option(names = "--skill", split = ",", description = "本轮点名的已绑定 Skill（可重复或用逗号分隔）")
  List<String> skills = List.of();

  private final Duration defaultTimeout;
  private final Duration maxTimeout;
  private final Duration shutdownGrace;
  private final SingleRunExecutor executor;
  private final IntConsumer haltAction;

  public RunCommand() {
    this(
        SingleRunRequest.DEFAULT_TIMEOUT,
        SingleRunRequest.DEFAULT_MAX_TIMEOUT,
        Duration.ofSeconds(3),
        null,
        Runtime.getRuntime()::halt);
  }

  RunCommand(
      Duration defaultTimeout,
      Duration maxTimeout,
      Duration shutdownGrace,
      SingleRunExecutor executor,
      IntConsumer haltAction) {
    this.defaultTimeout = defaultTimeout;
    this.maxTimeout = maxTimeout;
    this.shutdownGrace = shutdownGrace;
    this.executor = executor;
    this.haltAction = haltAction;
  }

  @Override
  public Integer call() {
    StageA stage =
        validateStageA(
            agent,
            message,
            stdin,
            resumeRunId,
            sessionId,
            exitOnPartial,
            timeoutSeconds,
            output,
            System.in,
            defaultTimeout,
            maxTimeout,
            skills);
    PrintStream machineOut = new PrintStream(System.out, true, StandardCharsets.UTF_8);
    if (stage.error() != null) {
      return reject(machineOut, stage, stage.error());
    }

    SingleRunRequest request = toRequest(stage);
    CancellationToken cancellationToken = new CancellationToken();
    SingleRunOutputWriter writer = new SingleRunOutputWriter(machineOut);
    Consumer<RunEvent> events = stage.format().isJsonLines() ? writer::writeEvent : null;

    String previousLogTarget = System.getProperty(LOG_TARGET_PROPERTY);
    String previousUnattended = System.getProperty(UNATTENDED_PROPERTY);
    PrintStream previousOut = System.out;
    SingleRunShutdownHook hook = null;
    int exitCode;
    try {
      System.setProperty(LOG_TARGET_PROPERTY, "System.err");
      System.setProperty(UNATTENDED_PROPERTY, "true");
      System.setOut(System.err);
      hook = SingleRunShutdownHook.install(cancellationToken, shutdownGrace, haltAction);
      SingleRunExecutor runtime = executor == null ? this::runSpring : executor;
      SingleRunOutput result = runtime.execute(request, cancellationToken, events);
      writer.writeFinal(stage.format(), result);
      reportMaxIterationsWarning(result);
      // 055：费用只写 stderr；stdout 仍是 033/035 的固定形状（writer.writeFinal 不读 cost 分量）。
      renderCost(result);
      exitCode = result.exitCode();
    } catch (SessionBusyException busy) {
      SingleRunError error =
          new SingleRunError(
              SingleRunError.SESSION_BUSY,
              safe(busy.getMessage() == null ? "会话正在等待交互响应，暂不可发送新消息" : busy.getMessage()));
      writer.writeFinal(
          stage.format(), SingleRunOutput.rejected(stage.agent(), error, Instant.now()));
      System.err.println(
          "sableos run: " + SingleRunError.SESSION_BUSY + " - " + safe(error.message()));
      exitCode = SingleRunExitCode.INPUT_ERROR.code();
    } catch (RuntimeException failure) {
      String detail = safe(failure.getMessage() == null ? "执行失败" : failure.getMessage());
      writer.writeFinal(stage.format(), executionFailure(stage, request));
      System.err.println("sableos run: " + SingleRunError.EXECUTION_FAILED + " - " + detail);
      exitCode = SingleRunExitCode.FAILED.code();
    } finally {
      System.setOut(previousOut);
      restoreProperty(LOG_TARGET_PROPERTY, previousLogTarget);
      restoreProperty(UNATTENDED_PROPERTY, previousUnattended);
    }

    if (hook != null) {
      hook.settle();
      if (hook.signalTriggered()) {
        // 信号路径不能返回 SableOsCli.main 后再次 System.exit，必须由钩子 halt(130)。
        hook.awaitHalted();
      } else {
        hook.uninstall();
      }
    }
    machineOut.flush();
    return exitCode;
  }

  /**
   * 把阶段 A 结果翻译成执行请求。
   *
   * <p>恢复请求故意不带 {@code --session}：恢复目标已经蕴含会话，再传一个会让「接着跑」变成「在另一个会话里重新开始」。
   *
   * @param stage 阶段 A 结果
   * @return 单次执行请求
   */
  private SingleRunRequest toRequest(StageA stage) {
    String operatorId = System.getProperty("user.name", "unknown");
    if (stage.resume()) {
      return SingleRunRequest.resumeOf(
          stage.agent(), stage.resumeRunId(), stage.format(), operatorId);
    }
    return new SingleRunRequest(
        stage.agent(),
        stage.message(),
        stage.format(),
        stage.timeout(),
        sessionId,
        operatorId,
        cost,
        stage.skills(),
        false,
        null,
        exitOnPartial ? Boolean.TRUE : null);
  }

  /**
   * 035：撞满轮数时在 stderr 补一句人类可读的诊断。
   *
   * <p>只写 stderr：033 的 {@code --output text} 契约要求 stdout 只有答复正文，{@code json} 的 12 个顶层字段也不允许追加，
   * 所以「这次是被轮数上限停下的」只能走诊断流；它不冒充错误，退出码仍是 0。
   */
  private static void renderCost(SingleRunOutput result) {
    if (result == null) {
      return;
    }
    RunCostTextRenderer.render(System.err, result.cost());
  }

  private static void reportMaxIterationsWarning(SingleRunOutput result) {
    if (result == null || !MAX_ITERATIONS_REASON.equals(result.terminalReason())) {
      return;
    }
    System.err.println("sableos run: 提示 - " + MAX_ITERATIONS_REASON + "（达到最大轮数，已停止）");
  }

  private SingleRunOutput runSpring(
      SingleRunRequest request, CancellationToken cancellationToken, Consumer<RunEvent> events) {
    try (ConfigurableApplicationContext context =
        new SpringApplicationBuilder(SableOsRuntime.class)
            .web(WebApplicationType.NONE)
            .bannerMode(Banner.Mode.OFF)
            .logStartupInfo(false)
            .registerShutdownHook(false)
            .properties(UNATTENDED_PROPERTY + "=true")
            .run()) {
      return context.getBean(SingleRunService.class).execute(request, cancellationToken, events);
    }
  }

  private int reject(PrintStream machineOut, StageA stage, SingleRunError error) {
    SingleRunOutput rejected = SingleRunOutput.rejected(stage.agent(), error, Instant.now());
    new SingleRunOutputWriter(machineOut).writeFinal(stage.format(), rejected);
    System.err.println("sableos run: " + safe(error.code()) + " - " + safe(error.message()));
    machineOut.flush();
    return SingleRunExitCode.INPUT_ERROR.code();
  }

  private static SingleRunOutput executionFailure(StageA stage, SingleRunRequest request) {
    String sessionId =
        request.sessionId() == null || request.sessionId().isBlank() ? null : request.sessionId();
    return SingleRunOutput.failed(
        stage.agent(),
        null,
        sessionId,
        null,
        new SingleRunError(SingleRunError.EXECUTION_FAILED, safe("执行失败")),
        0L,
        false,
        Instant.now());
  }

  /**
   * 阶段 A（零 Spring）校验：新任务。
   *
   * <p>未指定 {@code --stdin} 时绝不读取输入流；指定时最多读 {@link SingleRunRequest#STDIN_READ_LIMIT} 个字符。
   */
  static StageA validateStageA(
      String agent,
      String message,
      boolean stdin,
      Integer timeoutSeconds,
      String output,
      InputStream input,
      Duration defaultTimeout,
      Duration maxTimeout) {
    return validateStageA(
        agent,
        message,
        stdin,
        null,
        null,
        false,
        timeoutSeconds,
        output,
        input,
        defaultTimeout,
        maxTimeout,
        List.of());
  }

  /**
   * 阶段 A（零 Spring）校验：新任务或断点恢复。
   *
   * <p>{@code --resume} 与 {@code --message} / {@code --stdin} / {@code --session}
   * 互斥：恢复接着原会话和原有历史跑，再塞一条新消息会 让「原任务」变成这条新消息，模型看到的任务就错了。指定 {@code --resume} 时 {@code --agent}
   * 可省略——Agent 名只能从原运行记录里取，而阶段 A 没有存储访问，硬猜一个 Agent 会连到错误的 Profile 上。
   *
   * <p>056 的 {@code --exit-on-partial} 只与 v2 格式同用，与旧格式组合在这里拒绝。
   *
   * @param resumeRunId 恢复目标（null 表示普通新任务）
   * @param sessionId 复用会话（与恢复互斥）
   * @param exitOnPartial 056：v2 下部分完成是否返回退出码 3
   * @return 阶段 A 结果
   */
  static StageA validateStageA(
      String agent,
      String message,
      boolean stdin,
      String resumeRunId,
      String sessionId,
      boolean exitOnPartial,
      Integer timeoutSeconds,
      String output,
      InputStream input,
      Duration defaultTimeout,
      Duration maxTimeout,
      List<String> skills) {
    SingleRunOutputFormat format = SingleRunOutputFormat.fromCli(output);
    if (format == null) {
      return StageA.error(
          SingleRunOutputFormat.TEXT,
          agent,
          new SingleRunError(
              SingleRunError.INVALID_ARGUMENT, "输出模式仅支持 text、json、jsonl、json2、jsonl2"));
    }
    if (exitOnPartial && !format.isVersion2()) {
      return StageA.error(
          format,
          agent,
          new SingleRunError(
              SingleRunError.INVALID_ARGUMENT, "--exit-on-partial 只支持 json2 / jsonl2 输出"));
    }
    Duration defaultBudget =
        defaultTimeout == null ? SingleRunRequest.DEFAULT_TIMEOUT : defaultTimeout;
    Duration maxBudget = maxTimeout == null ? SingleRunRequest.DEFAULT_MAX_TIMEOUT : maxTimeout;
    Duration timeout =
        timeoutSeconds == null ? defaultBudget : Duration.ofSeconds(timeoutSeconds.longValue());
    if (invalidTimeout(timeoutSeconds, timeout, maxBudget)) {
      return StageA.error(
          format,
          agent,
          new SingleRunError(
              SingleRunError.INVALID_ARGUMENT, "timeout 必须在 1.." + maxBudget.toSeconds() + " 秒之间"));
    }
    if (resumeRunId != null) {
      if (skills != null && !skills.isEmpty()) {
        return StageA.error(
            format,
            agent,
            new SingleRunError(
                SingleRunError.INVALID_ARGUMENT, "--resume 与 --skill 互斥：恢复沿用原运行的提示"));
      }
      return validateResumeStageA(agent, message, stdin, resumeRunId, sessionId, timeout, format);
    }
    return validateNewTaskStageA(
        agent, message, stdin, input, format, timeout, exitOnPartial, skills);
  }

  /**
   * 新任务分支的阶段 A 校验（从 {@link #validateStageA} 拆出，避免 P3C 的 80 行上限）。
   *
   * <p>051 的点名 Skill 只做语法校验（安全名 / 空白 / 上限 / 去重），不读盘——阶段 A 是零 Spring 入口。
   */
  private static StageA validateNewTaskStageA(
      String agent,
      String message,
      boolean stdin,
      InputStream input,
      SingleRunOutputFormat format,
      Duration timeout,
      boolean exitOnPartial,
      List<String> skills) {
    if (agent == null || agent.isBlank()) {
      return StageA.error(
          format, agent, new SingleRunError(SingleRunError.INVALID_ARGUMENT, "必须指定 --agent"));
    }
    if (stdin == (message != null)) {
      return StageA.error(
          format,
          agent,
          new SingleRunError(SingleRunError.INVALID_ARGUMENT, "必须且只能指定 --message 或 --stdin 之一"));
    }
    String text = message;
    if (stdin) {
      try {
        text = readBounded(input);
      } catch (IOException failure) {
        return StageA.error(
            format, agent, new SingleRunError(SingleRunError.INVALID_ARGUMENT, "读取标准输入失败"));
      }
    }
    SingleRunRequest request =
        new SingleRunRequest(
            agent,
            text,
            format,
            timeout,
            null,
            null,
            null,
            skills,
            false,
            null,
            exitOnPartial ? Boolean.TRUE : null);
    SingleRunError inputError = request.stageOneInputError();
    if (inputError != null) {
      return StageA.error(format, agent, inputError);
    }
    return new StageA(
        format, agent, text, timeout, null, false, null, SkillSelection.normalize(skills).skills());
  }

  /** 恢复分支的阶段 A 校验：只拦参数组合错误，不去碰存储（拒绝留给阶段 B）。 */
  private static StageA validateResumeStageA(
      String agent,
      String message,
      boolean stdin,
      String resumeRunId,
      String sessionId,
      Duration timeout,
      SingleRunOutputFormat format) {
    if (resumeRunId.isBlank()) {
      return StageA.error(
          format,
          agent,
          new SingleRunError(SingleRunError.INVALID_ARGUMENT, "恢复必须指定 --resume <runId>，不能为空"));
    }
    if (message != null || stdin) {
      return StageA.error(
          format,
          agent,
          new SingleRunError(
              SingleRunError.INVALID_ARGUMENT,
              "--resume 与 --message / --stdin 互斥：恢复接着原会话运行，不接受新输入"));
    }
    if (sessionId != null && !sessionId.isBlank()) {
      return StageA.error(
          format,
          agent,
          new SingleRunError(SingleRunError.INVALID_ARGUMENT, "--resume 与 --session 互斥：恢复目标已包含会话"));
    }
    SingleRunError inputError =
        SingleRunRequest.resumeOf(agent, resumeRunId, format, null).stageOneInputError();
    if (inputError != null) {
      return StageA.error(format, agent, inputError);
    }
    return new StageA(format, agent, null, timeout, null, true, resumeRunId, List.of());
  }

  private static boolean invalidTimeout(
      Integer timeoutSeconds, Duration timeout, Duration maxBudget) {
    if (timeoutSeconds == null) {
      return false;
    }
    if (timeoutSeconds.intValue() < 1) {
      return true;
    }
    return timeout.compareTo(maxBudget) > 0;
  }

  private static String readBounded(InputStream input) throws IOException {
    if (input == null) {
      return "";
    }
    StringBuilder builder = new StringBuilder();
    Reader reader = new InputStreamReader(input, StandardCharsets.UTF_8);
    char[] buffer = new char[4096];
    while (builder.length() < SingleRunRequest.STDIN_READ_LIMIT) {
      int remaining = SingleRunRequest.STDIN_READ_LIMIT - builder.length();
      int read = reader.read(buffer, 0, Math.min(buffer.length, remaining));
      if (read < 0) {
        break;
      }
      builder.append(buffer, 0, read);
    }
    return builder.toString();
  }

  private static void restoreProperty(String name, String previous) {
    if (previous == null) {
      System.clearProperty(name);
    } else {
      System.setProperty(name, previous);
    }
  }

  private static String safe(String value) {
    return value == null ? null : SANITIZER.sanitizeForLog(value);
  }

  /**
   * 阶段 A 结果。
   *
   * @param resume 057：是否为断点恢复（恢复时 {@code message} 恒为 null）
   * @param resumeRunId 057：恢复目标
   */
  record StageA(
      SingleRunOutputFormat format,
      String agent,
      String message,
      Duration timeout,
      SingleRunError error,
      boolean resume,
      String resumeRunId,
      List<String> skills) {

    private static StageA error(SingleRunOutputFormat format, String agent, SingleRunError error) {
      return new StageA(format, agent, null, null, error, false, null, List.of());
    }
  }

  /** 可注入的执行器：生产启动 Spring，单测直接返回终态。 */
  @FunctionalInterface
  interface SingleRunExecutor {
    SingleRunOutput execute(
        SingleRunRequest request, CancellationToken cancellationToken, Consumer<RunEvent> events);
  }
}
