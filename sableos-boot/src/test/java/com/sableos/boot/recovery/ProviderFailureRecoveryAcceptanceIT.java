package com.sableos.boot.recovery;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sableos.cli.SableOsRuntime;
import com.sableos.core.agent.AgentService;
import com.sableos.core.profile.Profile;
import com.sableos.core.prompt.SessionSummarizer;
import com.sableos.core.prompt.SessionSummary;
import com.sableos.core.provider.FinishReason;
import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.recovery.RecoverySleeper;
import com.sableos.core.run.CancellationToken;
import com.sableos.core.run.MutableClock;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunEvent;
import com.sableos.core.run.RunEventBus;
import com.sableos.core.run.RunEventSubscriber;
import com.sableos.core.run.RunEventType;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.core.session.SessionMessage;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolExecutionAttributes;
import com.sableos.core.tool.ToolResult;
import com.sableos.tool.ToolRegistry;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 032 / TC-032-01~04：真实 Spring Boot 运行时、SQLite/V19、ReActLoop、ToolExecutor 与本地 OpenAI 兼容协议桩的端到端验收。
 *
 * <p>时钟由 {@link MutableClock} 控制，等待由 {@link TestRecoverySleeper} 推进，不在 CI
 * 中真实睡眠。所有断言只使用隔离工作区、临时数据库与受控桩，不依赖外网或真实密钥。
 */
@Tag("integration")
@SpringBootTest(
    classes = {SableOsRuntime.class, ProviderFailureRecoveryAcceptanceIT.RecoveryTestConfig.class})
class ProviderFailureRecoveryAcceptanceIT {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Instant T0 = Instant.parse("2026-12-06T00:00:00Z");
  private static final MutableClock CLOCK = new MutableClock(T0);
  private static final TestRecoverySleeper SLEEPER = new TestRecoverySleeper(CLOCK);
  private static final ScriptedStub STUB = ScriptedStub.start();
  private static final AtomicInteger SUMMARY_COUNT = new AtomicInteger();
  private static final Path WORKSPACE = tempWorkspace();
  private static final String PROFILE = "recovery-agent";
  private static final String TRACE = "4bf92f3577b34da6a3ce929d0e0e4736";
  private static final String NOTIFY = "notify_probe";
  private static final String WRITE = "write_probe";

  static {
    writeAgent(WORKSPACE.resolve("agents").resolve(PROFILE).resolve("AGENT.md"));
  }

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("workspace.root", WORKSPACE::toString);
    registry.add("sableos.providers[0].name", () -> "recovery-stub");
    registry.add("sableos.providers[0].type", () -> "openai");
    registry.add("sableos.providers[0].base-url", STUB::baseUrl);
    registry.add("sableos.providers[0].api-key", () -> "stub-key");
    registry.add("sableos.providers[0].models[stub-model].supports-streaming-text", () -> "true");
    registry.add(
        "sableos.providers[0].models[stub-model].supports-native-tool-calling", () -> "true");
    registry.add("sableos.provider.recovery.enabled", () -> "true");
    registry.add("sableos.provider.recovery.max-recoveries-per-step", () -> "1");
    registry.add("sableos.provider.recovery.min-remaining-budget-ms", () -> "500");
    registry.add("sableos.provider.recovery.rate-limit.default-wait-ms", () -> "1000");
    registry.add("sableos.provider.recovery.rate-limit.max-wait-ms", () -> "10000");
    registry.add("sableos.security.mode", () -> "unauthenticated-local");
    registry.add("spring.datasource.hikari.maximum-pool-size", () -> "4");
  }

  @AfterAll
  static void stopStub() {
    STUB.close();
  }

  @Autowired private AgentService agentService;
  @Autowired private RunCoordinator runCoordinator;
  @Autowired private RunEventBus runEventBus;
  @Autowired private SessionManager sessionManager;
  @Autowired private ToolRegistry toolRegistry;
  @Autowired private JdbcTemplate jdbc;

  private static final AtomicInteger NOTIFY_COUNT = new AtomicInteger();
  private static final AtomicInteger WRITE_COUNT = new AtomicInteger();

  @BeforeEach
  void reset() {
    CLOCK.set(T0);
    SLEEPER.reset();
    STUB.reset();
    SUMMARY_COUNT.set(0);
    NOTIFY_COUNT.set(0);
    WRITE_COUNT.set(0);
    register(
        NOTIFY, new CountingTool(NOTIFY, ToolExecutionAttributes.DEFAULT_UNKNOWN, NOTIFY_COUNT));
    register(WRITE, new CountingTool(WRITE, ToolExecutionAttributes.WRITE_SERIAL, WRITE_COUNT));
  }

  @Test
  @DisplayName("TC-032-01 429 后等待 2s 重试成功，两次尝试独立审计且历史 run 不串账")
  void rateLimitRecoversAndKeepsPerRunAudit() {
    Session session = sessionManager.getOrCreate("web", "tc01", PROFILE);
    jdbc.update(
        "insert into llm_calls (session_id, run_id, attempt_index, provider, model, success,"
            + " error_message, duration_ms, trace_id, finish_reason, failure_category,"
            + " recovery_action, created_at) values (?,?,?,?,?,?,?,?,?,?,?,?,?)",
        session.id(),
        "run_hist",
        1,
        "recovery-stub",
        "stub-model",
        0,
        "historical",
        5,
        TRACE,
        "ERROR",
        "UNRECOVERABLE",
        "NONE",
        T0.toEpochMilli());

    RunOutcome outcome = execute(session, "TC01 限流后继续", Duration.ofSeconds(5));

    assertThat(outcome.record.status()).isEqualTo(RunStatus.COMPLETED);
    assertThat(STUB.requests("TC01")).isEqualTo(2);
    assertThat(CLOCK.instant()).isEqualTo(T0.plusSeconds(2));
    assertThat(stages(outcome.events)).containsExactly("WAITING", "RECOVERED");
    assertThat(reasonCodes(outcome.events)).containsExactly("RATE_LIMIT_RETRY_AFTER", "RECOVERED");
    assertThat(terminalEvents(outcome.events)).hasSize(1);
    Map<String, Object> waiting = recoveryEvent(outcome.events, "WAITING").payload();
    assertThat(waiting.get("failureCategory")).isEqualTo("RATE_LIMIT");
    assertThat(((Number) waiting.get("waitMs")).longValue()).isEqualTo(2000L);

    List<AuditRow> calls = llmCalls(outcome.runId);
    assertThat(calls).hasSize(2);
    assertThat(calls.get(0).attemptIndex()).isEqualTo(1);
    assertThat(calls.get(0).success()).isFalse();
    assertThat(calls.get(0).finishReason()).isEqualTo("ERROR");
    assertThat(calls.get(0).failureCategory()).isEqualTo("RATE_LIMIT");
    assertThat(calls.get(0).recoveryAction()).isEqualTo("NONE");
    assertThat(calls.get(1).attemptIndex()).isEqualTo(2);
    assertThat(calls.get(1).success()).isTrue();
    assertThat(calls.get(1).finishReason()).isEqualTo("STOP");
    assertThat(calls.get(1).failureCategory()).isNull();
    assertThat(calls.get(1).recoveryAction()).isEqualTo("RETRY_AFTER_BACKOFF");
    assertThat(calls.get(1).totalTokens()).isNotNull();
    assertThat(llmCalls("run_hist")).hasSize(1);
  }

  @Test
  @DisplayName("TC-032-02 无预算、鉴权错误、等待取消与再次限流均无多余调用")
  void budgetAuthCancelAndExhaustionBoundaries() throws Exception {
    RunOutcome overBudget =
        execute(
            sessionManager.getOrCreate("web", "tc02-budget", PROFILE),
            "TC02_BUDGET 预算不足",
            Duration.ofSeconds(5));
    assertThat(STUB.requests("TC02_BUDGET")).isEqualTo(1);
    assertThat(overBudget.record.status()).isEqualTo(RunStatus.FAILED);
    assertThat(overBudget.record.terminalReason()).isEqualTo("WAIT_EXCEEDS_BUDGET");
    assertThat(stages(overBudget.events)).containsExactly("ABORTED");
    assertThat(terminalEvents(overBudget.events)).hasSize(1);

    RunOutcome auth =
        execute(
            sessionManager.getOrCreate("web", "tc02-auth", PROFILE),
            "TC02_AUTH 鉴权失败",
            Duration.ofSeconds(5));
    assertThat(STUB.requests("TC02_AUTH")).isEqualTo(1);
    assertThat(auth.record.status()).isEqualTo(RunStatus.FAILED);
    assertThat(auth.record.terminalReason()).isEqualTo("AUTH_OR_PERMISSION_ERROR");
    assertThat(stages(auth.events)).containsExactly("ABORTED");
    assertThat(auth.record.errorMessage()).doesNotContain("sk-supersecret-1234567890");
    assertThat(llmCalls(auth.runId)).hasSize(1);
    assertThat(llmCalls(auth.runId).get(0).failureCategory()).isEqualTo("UNRECOVERABLE");

    RunOutcome cancelled = executeCancelled("TC02_CANCEL 等待中取消");
    assertThat(STUB.requests("TC02_CANCEL")).isEqualTo(1);
    assertThat(cancelled.record.status()).isEqualTo(RunStatus.CANCELLED);
    assertThat(cancelled.record.terminalReason()).isEqualTo("USER_CANCELLED");
    assertThat(stages(cancelled.events)).containsExactly("WAITING", "ABORTED");
    assertThat(reasonCodes(cancelled.events)).contains("CANCELLED_DURING_WAIT");
    assertThat(terminalEvents(cancelled.events)).hasSize(1);

    RunOutcome exhausted =
        execute(
            sessionManager.getOrCreate("web", "tc02-exhausted", PROFILE),
            "TC02_EXHAUSTED 再次限流",
            Duration.ofSeconds(5));
    assertThat(STUB.requests("TC02_EXHAUSTED")).isEqualTo(2);
    assertThat(exhausted.record.status()).isEqualTo(RunStatus.FAILED);
    assertThat(exhausted.record.terminalReason()).isEqualTo("RECOVERY_EXHAUSTED");
    assertThat(stages(exhausted.events)).containsExactly("WAITING", "ABORTED");
    assertThat(llmCalls(exhausted.runId)).hasSize(2);
  }

  @Test
  @DisplayName("TC-032-03 上下文超长有界压缩；必需内容超限不再重发")
  void contextTooLongCompressesOrAbortsWithinBudget() throws Exception {
    Session recoverable = sessionManager.getOrCreate("web", "tc03a", PROFILE);
    recoverable.appendUserMessage("TC03A history one " + "A".repeat(6000));
    recoverable.appendAssistantMessage(
        new ProviderResponse(
            "history answer one " + "B".repeat(6000), List.of(), null, FinishReason.STOP));
    recoverable.appendUserMessage("TC03A history two " + "C".repeat(3000));
    recoverable.appendAssistantMessage(
        new ProviderResponse(
            "",
            List.of(new ToolCallRequest("history-call", NOTIFY, "{}")),
            null,
            FinishReason.TOOL_CALLS));
    recoverable.appendToolResult("history-call", NOTIFY, ToolResult.success("history done"));
    sessionManager.save(recoverable);

    RunOutcome compressed = execute(recoverable, "TC03A 当前任务目标：继续日报", Duration.ofSeconds(5));
    assertThat(compressed.record.status()).isEqualTo(RunStatus.COMPLETED);
    assertThat(STUB.requests("TC03A")).isEqualTo(2);
    assertThat(stages(compressed.events)).containsExactly("COMPRESSING", "RECOVERED");
    List<String> bodies = STUB.bodies("TC03A");
    assertThat(bodies).hasSize(2);
    assertThat(bodies.get(1)).isNotEqualTo(bodies.get(0));
    assertThat(bodies.get(1).length()).isLessThan(bodies.get(0).length());
    assertNoOrphanToolResults(bodies.get(1));
    assertThat(bodies.get(1)).contains("当前任务目标");
    List<AuditRow> calls = llmCalls(compressed.runId);
    assertThat(calls).hasSize(2);
    assertThat(calls.get(1).attemptIndex()).isEqualTo(2);
    assertThat(calls.get(1).recoveryAction()).isEqualTo("COMPRESS_AND_RETRY");

    RunOutcome mandatory =
        execute(
            sessionManager.getOrCreate("web", "tc03b", PROFILE),
            "TC03B " + "x".repeat(18000),
            Duration.ofSeconds(5));
    assertThat(STUB.requests("TC03B")).isEqualTo(1);
    assertThat(mandatory.record.status()).isEqualTo(RunStatus.FAILED);
    assertThat(mandatory.record.terminalReason()).isEqualTo("MANDATORY_CONTENT_EXCEEDS_BUDGET");
    assertThat(stages(mandatory.events)).containsExactly("COMPRESSING", "ABORTED");
  }

  @Test
  @DisplayName("TC-032-04 纯文本截断续写不重复；残缺工具调用零执行且副作用不重放")
  void truncatedTextContinuesAndIncompleteToolCallsNeverRun() {
    RunOutcome continued =
        execute(
            sessionManager.getOrCreate("web", "tc04a", PROFILE),
            "TC04A 截断续写",
            Duration.ofSeconds(5));

    assertThat(continued.record.status()).isEqualTo(RunStatus.COMPLETED);
    assertThat(continued.record.partialOutputIncomplete()).isFalse();
    assertThat(textDeltas(continued.events)).isEqualTo("巡检已完成，结果摘要：第一部分，第二部分已归档。");
    assertThat(STUB.requests("TC04A")).isEqualTo(3);
    assertThat(NOTIFY_COUNT.get()).isEqualTo(1);
    assertThat(WRITE_COUNT.get()).isEqualTo(1);
    assertThat(toolInvocations(continued.runId)).hasSize(2);
    List<AuditRow> calls = llmCalls(continued.runId);
    assertThat(calls).hasSize(3);
    assertThat(calls.get(1).attemptIndex()).isEqualTo(1);
    assertThat(calls.get(1).finishReason()).isEqualTo("LENGTH");
    assertThat(calls.get(1).failureCategory()).isEqualTo("OUTPUT_TRUNCATED");
    assertThat(calls.get(1).recoveryAction()).isEqualTo("NONE");
    assertThat(calls.get(2).attemptIndex()).isEqualTo(2);
    assertThat(calls.get(2).finishReason()).isEqualTo("STOP");
    assertThat(calls.get(2).recoveryAction()).isEqualTo("CONTINUE_TRUNCATED");

    RunOutcome incomplete =
        execute(
            sessionManager.getOrCreate("web", "tc04b", PROFILE),
            "TC04B 残缺工具调用",
            Duration.ofSeconds(5));

    assertThat(incomplete.record.status()).isEqualTo(RunStatus.FAILED);
    assertThat(incomplete.record.partialOutputIncomplete()).isTrue();
    assertThat(STUB.requests("TC04B")).isEqualTo(2);
    assertThat(NOTIFY_COUNT.get()).isEqualTo(2);
    assertThat(WRITE_COUNT.get()).isEqualTo(2);
    assertThat(toolStarts(incomplete.events)).isEqualTo(2);
    assertThat(toolInvocations(incomplete.runId)).hasSize(2);
    assertThat(stages(incomplete.events)).containsExactly("ABORTED");
    assertThat(reasonCodes(incomplete.events)).containsExactly("INCOMPLETE_TOOL_CALL");
  }

  private RunOutcome execute(Session session, String message, Duration timeout) {
    String runId = accept(session, timeout);
    List<RunEvent> events = new CopyOnWriteArrayList<>();
    AutoCloseable subscription = subscribe(runId, events);
    runCoordinator.publishAccepted(runId);
    try (RunContext.Scope ignored = RunContext.open(runCoordinator.context(runId))) {
      try {
        agentService.process(session, message);
      } catch (RuntimeException expected) {
        // 失败/取消终态由 AgentService 与 RunCoordinator 收敛，这里只保留事件与记录。
      }
    } finally {
      close(subscription);
    }
    return outcome(runId, events);
  }

  private RunOutcome executeCancelled(String message) throws Exception {
    Session session = sessionManager.getOrCreate("web", "tc02-cancel", PROFILE);
    String runId = accept(session, Duration.ofSeconds(5));
    List<RunEvent> events = new CopyOnWriteArrayList<>();
    AutoCloseable subscription = subscribe(runId, events);
    runCoordinator.publishAccepted(runId);
    SLEEPER.enableBlocking();
    AtomicReference<Throwable> unexpected = new AtomicReference<>();
    Thread worker =
        Thread.ofVirtual()
            .start(
                () -> {
                  try (RunContext.Scope ignored = RunContext.open(runCoordinator.context(runId))) {
                    try {
                      agentService.process(session, message);
                    } catch (RuntimeException expected) {
                      // 取消路径预期抛 RunCancelledException。
                    }
                  } catch (RuntimeException error) {
                    unexpected.set(error);
                  }
                });
    assertThat(SLEEPER.awaitEntered()).isTrue();
    runCoordinator
        .context(runId)
        .cancellationToken()
        .cancel(CancellationToken.Cause.USER_CANCELLED);
    worker.join(5_000);
    close(subscription);
    SLEEPER.reset();
    assertThat(worker.isAlive()).isFalse();
    assertThat(unexpected.get()).isNull();
    return outcome(runId, events);
  }

  private String accept(Session session, Duration timeout) {
    return runCoordinator.accept(
        new RunCoordinator.Request(
            session.id(), PROFILE, "it_032", RunMode.NORMAL, "u-032", TRACE, timeout, null));
  }

  private AutoCloseable subscribe(String runId, List<RunEvent> events) {
    return runEventBus.subscribe(
        runId,
        new RunEventSubscriber() {
          @Override
          public boolean offer(RunEvent event) {
            events.add(event);
            return true;
          }

          @Override
          public void closeOnOverflow() {}

          @Override
          public void close() {}
        });
  }

  private RunOutcome outcome(String runId, List<RunEvent> events) {
    RunRecord record = runCoordinator.find(runId).orElseThrow();
    return new RunOutcome(runId, record, List.copyOf(events));
  }

  private List<AuditRow> llmCalls(String runId) {
    return jdbc.query(
        "select attempt_index, success, finish_reason, failure_category, recovery_action,"
            + " total_tokens from llm_calls where run_id=? order by id asc",
        (rs, rowNum) ->
            new AuditRow(
                rs.getInt("attempt_index"),
                rs.getInt("success") != 0,
                rs.getString("finish_reason"),
                rs.getString("failure_category"),
                rs.getString("recovery_action"),
                (Integer) rs.getObject("total_tokens")),
        runId);
  }

  private List<Map<String, Object>> toolInvocations(String runId) {
    return jdbc.queryForList(
        "select tool_name, tool_call_id, execution_mode from tool_invocations"
            + " where run_id=? order by id asc",
        runId);
  }

  private void register(String name, SableTool tool) {
    if (!toolRegistry.contains(name)) {
      toolRegistry.register(tool);
    }
  }

  private static List<RunEvent> terminalEvents(List<RunEvent> events) {
    return events.stream().filter(event -> event.type() == RunEventType.RUN_TERMINAL).toList();
  }

  private static List<String> stages(List<RunEvent> events) {
    return recoveryEvents(events).stream()
        .map(event -> String.valueOf(event.payload().get("stage")))
        .toList();
  }

  private static List<String> reasonCodes(List<RunEvent> events) {
    return recoveryEvents(events).stream()
        .map(event -> String.valueOf(event.payload().get("reasonCode")))
        .toList();
  }

  private static RunEvent recoveryEvent(List<RunEvent> events, String stage) {
    return recoveryEvents(events).stream()
        .filter(event -> stage.equals(String.valueOf(event.payload().get("stage"))))
        .findFirst()
        .orElseThrow();
  }

  private static List<RunEvent> recoveryEvents(List<RunEvent> events) {
    return events.stream().filter(event -> event.type() == RunEventType.RECOVERY_STAGE).toList();
  }

  private static String textDeltas(List<RunEvent> events) {
    return events.stream()
        .filter(event -> event.type() == RunEventType.TEXT_DELTA)
        .map(event -> String.valueOf(event.payload().get("text")))
        .collect(Collectors.joining());
  }

  private static long toolStarts(List<RunEvent> events) {
    return events.stream().filter(event -> event.type() == RunEventType.TOOL_STARTED).count();
  }

  private static void assertNoOrphanToolResults(String requestBody) throws Exception {
    JsonNode root = MAPPER.readTree(requestBody);
    List<String> announced = new ArrayList<>();
    for (JsonNode message : root.path("messages")) {
      if ("assistant".equals(message.path("role").asText())) {
        for (JsonNode call : message.path("tool_calls")) {
          announced.add(call.path("id").asText());
        }
      }
      if ("tool".equals(message.path("role").asText())) {
        assertThat(announced).contains(message.path("tool_call_id").asText());
      }
    }
  }

  private static void close(AutoCloseable closeable) {
    try {
      closeable.close();
    } catch (Exception ignored) {
      // 订阅关闭失败不影响断言结果。
    }
  }

  private static Path tempWorkspace() {
    try {
      return Files.createTempDirectory("sableos-032");
    } catch (IOException error) {
      throw new IllegalStateException(error);
    }
  }

  private static void writeAgent(Path file) {
    try {
      Files.createDirectories(file.getParent());
      Files.writeString(
          file,
          """
          ---
          name: recovery-agent
          description: 032 acceptance
          provider:
            name: recovery-stub
            model: stub-model
          tools:
            - notify_probe
            - write_probe
          settings:
            max_iterations: 4
          ---
          按任务目标执行，并在需要时调用已声明工具。
          """);
    } catch (IOException error) {
      throw new IllegalStateException(error);
    }
  }

  private record RunOutcome(String runId, RunRecord record, List<RunEvent> events) {}

  private record AuditRow(
      int attemptIndex,
      boolean success,
      String finishReason,
      String failureCategory,
      String recoveryAction,
      Integer totalTokens) {}

  private static final class CountingTool implements SableTool {

    private final String name;
    private final ToolExecutionAttributes attributes;
    private final AtomicInteger executions;

    private CountingTool(
        String name, ToolExecutionAttributes attributes, AtomicInteger executions) {
      this.name = name;
      this.attributes = attributes;
      this.executions = executions;
    }

    @Override
    public String getName() {
      return name;
    }

    @Override
    public String getDescription() {
      return "032 副作用计数探针";
    }

    @Override
    public String getInputSchema() {
      return "{\"type\":\"object\",\"properties\":{}}";
    }

    @Override
    public ToolExecutionAttributes executionAttributes() {
      return attributes;
    }

    @Override
    public ToolResult execute(JsonNode input) {
      executions.incrementAndGet();
      return ToolResult.success("executed:" + name);
    }
  }

  /** 受控等待：正常路径推进时钟；取消样本阻塞到令牌取消后立即返回。 */
  private static final class TestRecoverySleeper implements RecoverySleeper {

    private final MutableClock clock;
    private volatile boolean blocking;
    private volatile CountDownLatch entered = new CountDownLatch(1);

    private TestRecoverySleeper(MutableClock clock) {
      this.clock = clock;
    }

    private void reset() {
      blocking = false;
      entered = new CountDownLatch(1);
    }

    private void enableBlocking() {
      blocking = true;
      entered = new CountDownLatch(1);
    }

    private boolean awaitEntered() throws InterruptedException {
      return entered.await(3, TimeUnit.SECONDS);
    }

    @Override
    public boolean await(
        Duration duration, Instant deadlineAt, CancellationToken cancellationToken) {
      entered.countDown();
      if (blocking) {
        while (!cancelled(cancellationToken)) {
          LockSupport.parkNanos(1_000_000L);
        }
        return false;
      }
      if (cancelled(cancellationToken) || !clock.instant().isBefore(deadlineAt)) {
        return false;
      }
      Instant target = clock.instant().plus(duration);
      if (target.isAfter(deadlineAt)) {
        target = deadlineAt;
      }
      clock.set(target);
      return clock.instant().isBefore(deadlineAt);
    }

    private static boolean cancelled(CancellationToken token) {
      return token != null && token.isCancelled();
    }
  }

  @TestConfiguration
  static class RecoveryTestConfig {

    @Bean
    @Primary
    Clock recoveryClock() {
      return CLOCK;
    }

    @Bean
    @Primary
    RecoverySleeper acceptanceRecoverySleeper() {
      return SLEEPER;
    }

    @Bean
    @Primary
    SessionSummarizer acceptanceSessionSummarizer() {
      return new ControlledSummarizer();
    }
  }

  /** 受控摘要器：TC-032-03 只验证调用被捕获，不让摘要再占用脚本化上游请求序号。 */
  private static final class ControlledSummarizer implements SessionSummarizer {

    @Override
    public SummaryGenerationResult summarize(
        Session session,
        Profile profile,
        SessionSummary previousActive,
        List<SessionMessage> messagesToCover,
        int targetCoveredUntilIndex,
        int maxSummaryTokens) {
      SUMMARY_COUNT.incrementAndGet();
      return new SummaryGenerationResult(true, "受控历史摘要", 8, null, null, messagesToCover.size());
    }
  }

  /** 本地 OpenAI 兼容协议桩：按请求正文中的场景标记返回固定脚本，并记录每个场景的请求正文。 */
  private static final class ScriptedStub implements AutoCloseable {

    private static final List<String> MARKERS =
        List.of(
            "TC01",
            "TC02_BUDGET",
            "TC02_AUTH",
            "TC02_CANCEL",
            "TC02_EXHAUSTED",
            "TC03A",
            "TC03B",
            "TC04A",
            "TC04B");

    private final HttpServer server;
    private final Map<String, AtomicInteger> counts = new ConcurrentHashMap<>();
    private final Map<String, List<String>> bodies = new ConcurrentHashMap<>();

    private ScriptedStub(HttpServer server) {
      this.server = server;
    }

    private static ScriptedStub start() {
      try {
        HttpServer server =
            HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        ScriptedStub stub = new ScriptedStub(server);
        server.createContext("/", stub::handle);
        server.start();
        return stub;
      } catch (IOException error) {
        throw new IllegalStateException(error);
      }
    }

    private void reset() {
      counts.clear();
      bodies.clear();
    }

    private int requests(String marker) {
      AtomicInteger count = counts.get(marker);
      return count == null ? 0 : count.get();
    }

    private List<String> bodies(String marker) {
      return bodies.getOrDefault(marker, List.of());
    }

    private String baseUrl() {
      return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private void handle(HttpExchange exchange) throws IOException {
      String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
      String marker = markerOf(body);
      int index = 0;
      if (marker != null) {
        bodies.computeIfAbsent(marker, key -> new CopyOnWriteArrayList<>()).add(body);
        index = counts.computeIfAbsent(marker, key -> new AtomicInteger()).getAndIncrement();
      }
      Response response = script(marker, index);
      response.headers().forEach((key, value) -> exchange.getResponseHeaders().set(key, value));
      byte[] payload = response.body().getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(response.status(), payload.length);
      exchange.getResponseBody().write(payload);
      exchange.close();
    }

    private static String markerOf(String body) {
      for (String marker : MARKERS) {
        if (body.contains(marker)) {
          return marker;
        }
      }
      return null;
    }

    private static Response script(String marker, int index) throws IOException {
      if (marker == null) {
        return error(500, "unknown_error", "missing scenario marker");
      }
      switch (marker) {
        case "TC01":
          return index == 0 ? rateLimit("2") : sseText(List.of("恢复成功"), "stop");
        case "TC02_BUDGET":
          return rateLimit("6");
        case "TC02_AUTH":
          return error(401, "invalid_api_key", "bad key sk-supersecret-1234567890");
        case "TC02_CANCEL":
          return rateLimit("2");
        case "TC02_EXHAUSTED":
          return rateLimit("1");
        case "TC03A":
          return index == 0 ? contextTooLong() : sseText(List.of("压缩后成功"), "stop");
        case "TC03B":
          return contextTooLong();
        case "TC04A":
          return switch (index) {
            case 0 -> sseToolCalls();
            case 1 -> sseText(List.of("巡检已完成，结果摘要：第一部分"), "length");
            default -> sseText(List.of("结果摘要：第一部分，第二部分已归档。"), "stop");
          };
        case "TC04B":
          return index == 0 ? sseToolCalls() : sseIncompleteToolCall();
        default:
          return error(500, "unknown_error", "unexpected marker");
      }
    }

    private static Response rateLimit(String retryAfter) {
      return new Response(
          429,
          Map.of("Retry-After", retryAfter, "Content-Type", "application/json"),
          "{\"error\":{\"code\":\"rate_limit_exceeded\",\"message\":\"Rate limit reached\"}}");
    }

    private static Response contextTooLong() {
      return new Response(
          400,
          Map.of("Content-Type", "application/json"),
          "{\"error\":{\"code\":\"context_length_exceeded\",\"message\":\"maximum context length is 8192 tokens\",\"context_window\":8192}}");
    }

    private static Response error(int status, String code, String message) {
      ObjectNode root = MAPPER.createObjectNode();
      ObjectNode error = root.putObject("error");
      error.put("code", code);
      error.put("message", message);
      return new Response(status, Map.of("Content-Type", "application/json"), root.toString());
    }

    private static Response sseToolCalls() throws IOException {
      StringBuilder body = new StringBuilder();
      ObjectNode chunk = MAPPER.createObjectNode();
      ArrayNode choices = chunk.putArray("choices");
      ObjectNode choice = choices.addObject();
      ObjectNode delta = choice.putObject("delta");
      ArrayNode calls = delta.putArray("tool_calls");
      calls.add(toolCall(0, "call-notify", NOTIFY, "{}"));
      calls.add(toolCall(1, "call-write", WRITE, "{\"path\":\"report.txt\"}"));
      choice.putNull("finish_reason");
      body.append("data: ").append(MAPPER.writeValueAsString(chunk)).append("\n\n");
      body.append("data: ")
          .append(MAPPER.writeValueAsString(finishChunk("tool_calls")))
          .append("\n\n");
      body.append("data: [DONE]\n\n");
      return sse(body.toString());
    }

    private static Response sseIncompleteToolCall() throws IOException {
      StringBuilder body = new StringBuilder();
      ObjectNode chunk = MAPPER.createObjectNode();
      ArrayNode choices = chunk.putArray("choices");
      ObjectNode choice = choices.addObject();
      ObjectNode delta = choice.putObject("delta");
      delta.put("content", "半截正文");
      ArrayNode calls = delta.putArray("tool_calls");
      calls.add(toolCall(0, "call-incomplete", WRITE, "{\"path\":\"a.txt\",\"content\":\"半截"));
      choice.putNull("finish_reason");
      body.append("data: ").append(MAPPER.writeValueAsString(chunk)).append("\n\n");
      body.append("data: ").append(MAPPER.writeValueAsString(finishChunk("length"))).append("\n\n");
      body.append("data: [DONE]\n\n");
      return sse(body.toString());
    }

    private static ObjectNode toolCall(int index, String id, String name, String arguments) {
      ObjectNode call = MAPPER.createObjectNode();
      call.put("index", index);
      call.put("id", id);
      call.put("type", "function");
      ObjectNode function = call.putObject("function");
      function.put("name", name);
      function.put("arguments", arguments);
      return call;
    }

    private static ObjectNode finishChunk(String finishReason) {
      ObjectNode chunk = MAPPER.createObjectNode();
      ArrayNode choices = chunk.putArray("choices");
      ObjectNode choice = choices.addObject();
      choice.putObject("delta");
      choice.put("finish_reason", finishReason);
      ObjectNode usage = chunk.putObject("usage");
      usage.put("prompt_tokens", 20);
      usage.put("completion_tokens", 6);
      usage.put("total_tokens", 26);
      return chunk;
    }

    private static Response sseText(List<String> deltas, String finishReason) throws IOException {
      StringBuilder body = new StringBuilder();
      for (String delta : deltas) {
        ObjectNode chunk = MAPPER.createObjectNode();
        ArrayNode choices = chunk.putArray("choices");
        ObjectNode choice = choices.addObject();
        choice.putObject("delta").put("content", delta);
        choice.putNull("finish_reason");
        body.append("data: ").append(MAPPER.writeValueAsString(chunk)).append("\n\n");
      }
      body.append("data: ")
          .append(MAPPER.writeValueAsString(finishChunk(finishReason)))
          .append("\n\n");
      body.append("data: [DONE]\n\n");
      return sse(body.toString());
    }

    private static Response sse(String body) {
      return new Response(200, Map.of("Content-Type", "text/event-stream"), body);
    }

    @Override
    public void close() {
      server.stop(0);
    }

    private record Response(int status, Map<String, String> headers, String body) {
      private Response {
        headers = new LinkedHashMap<>(headers);
      }
    }
  }
}
