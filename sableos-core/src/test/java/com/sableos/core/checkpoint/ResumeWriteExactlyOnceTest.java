package com.sableos.core.checkpoint;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.run.RunContext;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.session.Session;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolCatalog;
import com.sableos.core.tool.ToolExecutionAttributes;
import com.sableos.core.tool.ToolExecutionMode;
import com.sableos.core.tool.ToolExecutor;
import com.sableos.core.tool.ToolInvocationAuditor;
import com.sableos.core.tool.ToolResult;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 057 验收场景「读文件 → 改文件 → 跑测试」的中断恢复：
 *
 * <ol>
 *   <li>改文件已成功且结果已回填；
 *   <li>在「跑测试」开始前中断（未写收尾快照）；
 *   <li>重启后按已有历史续跑，模型再次请求同一个工具调用。
 * </ol>
 *
 * <p>断言：写入只发生一次；已确认调用被识别；快照链完整带出「哪些调用在外」。
 */
class ResumeWriteExactlyOnceTest {

  private static final String RUN_ID = "run_057";
  private static final String SESSION_ID = "sess_057";
  private static final Instant NOW = Instant.parse("2026-12-13T10:00:00Z");

  private final AtomicInteger writeExecutions = new AtomicInteger();
  private final AtomicInteger readExecutions = new AtomicInteger();
  private StubStore store;
  private RunCheckpointService checkpoints;
  private ToolExecutor executor;

  @BeforeEach
  void setUp() {
    store = new StubStore();
    checkpoints =
        new RunCheckpointService(
            store,
            null,
            null,
            new SensitiveDataSanitizer(List.of()),
            Clock.fixed(NOW, ZoneOffset.UTC),
            null);
    ToolCatalog catalog =
        new ToolCatalog() {
          @Override
          public List<SableTool> toolsFor(com.sableos.core.profile.Profile profile) {
            return List.of(readFile(), writeFile());
          }

          @Override
          public SableTool find(String name) {
            if ("read_file".equals(name)) {
              return readFile();
            }
            if ("write_file".equals(name)) {
              return writeFile();
            }
            return null;
          }
        };
    executor =
        new ToolExecutor(
            catalog,
            new NoopAuditor(),
            new SensitiveDataSanitizer(List.of()),
            null,
            null,
            null,
            null,
            null,
            Clock.fixed(NOW, ZoneOffset.UTC),
            null,
            null,
            null,
            null,
            null,
            checkpoints);
  }

  @Test
  @DisplayName("中断后续跑：同一 toolCallId 的写入只执行一次，其余进度原样保留")
  void interruptedWriteIsNotReplayed() {
    Session session = new Session(SESSION_ID, "agent", "cli-run", "alice");
    session.appendUserMessage("读文件，改文件，跑测试");

    // —— 第一段：在同一运行上下文里读文件 + 改文件（正常完成） ——
    try (RunContext.Scope ignored = RunContext.open(context(RUN_ID))) {
      checkpoints.taskStarted(RUN_ID, SESSION_ID, session, 42_000L);

      ToolResult readResult =
          executor.execute(
              SESSION_ID, new ToolCallRequest("call-read", "read_file", "{\"path\":\"a.txt\"}"));
      session.appendToolResult("call-read", "read_file", readResult);

      ToolResult writeResult =
          executor.execute(
              SESSION_ID,
              new ToolCallRequest(
                  "call-write", "write_file", "{\"path\":\"a.txt\",\"text\":\"x\"}"));
      session.appendToolResult("call-write", "write_file", writeResult);

      assertThat(readExecutions).hasValue(1);
      assertThat(writeExecutions).hasValue(1);
    }

    // —— 进程中断：没有收尾快照，最新一条仍是 RUNNING（可恢复 / 需核对） ——
    RunCheckpoint latest = store.latest(RUN_ID).orElseThrow();
    assertThat(latest.status()).isEqualTo(CheckpointStatus.RUNNING);
    assertThat(ResumeState.of(latest)).isEqualTo(ResumeState.UNKNOWN);

    CheckpointPayload snapshot = CheckpointPayloadCodec.decode(latest.payloadJson());
    assertThat(snapshot.callsNeedingVerification()).isEmpty();
    assertThat(snapshot.confirmedResults())
        .extracting(CheckpointPayload.ConfirmedResult::toolCallId)
        .contains("call-read", "call-write");

    // —— 重启：新进程从最新快照重建「已确认」集合 ——
    RunCheckpointService restarted =
        new RunCheckpointService(
            store,
            null,
            null,
            new SensitiveDataSanitizer(List.of()),
            Clock.fixed(NOW, ZoneOffset.UTC),
            null);
    assertThat(restarted.loadConfirmed(RUN_ID)).contains("call-read", "call-write");

    ToolExecutor restartedExecutor = newToolExecutor(restarted);
    String resumedRunId = "run_057_resumed";
    try (RunContext.Scope ignored = RunContext.open(context(resumedRunId))) {
      restarted.taskStarted(resumedRunId, SESSION_ID, session, 42_000L);
      // 恢复编排在受理新运行后立即继承原运行的已确认进度（否则重放拦截查的是新运行的空集合）。
      assertThat(restarted.inheritProgress(resumedRunId, RUN_ID)).isEqualTo(2);
      // 恢复后模型重复请求同一个写入（这次换了新的 toolCallId 也不算重放——按调用标识判定）。
      ToolResult replayed =
          restartedExecutor.execute(
              SESSION_ID,
              new ToolCallRequest(
                  "call-write", "write_file", "{\"path\":\"a.txt\",\"text\":\"x\"}"));
      assertThat(replayed.success()).isFalse();
      assertThat(replayed.errorMessage()).contains("[SKIPPED:ALREADY_CONFIRMED]");

      // 真正的新调用（跑测试）照常执行。
      ToolResult tests =
          restartedExecutor.execute(
              SESSION_ID, new ToolCallRequest("call-test", "run_tests", "{\"cmd\":\"pytest\"}"));
      assertThat(tests.success()).isTrue();
    }

    // 写入总共只发生了一次——中断与恢复都没有触发第二次。
    assertThat(writeExecutions).hasValue(1);
    assertThat(readExecutions).hasValue(1);
  }

  @Test
  @DisplayName("有副作用但未回填结果的调用在收尾快照里必须标 UNKNOWN")
  void inFlightSideEffectIsMarkedUnknown() {
    Session session = new Session(SESSION_ID, "agent", "cli-run", "alice");
    session.appendUserMessage("改文件");

    try (RunContext.Scope ignored = RunContext.open(context(RUN_ID))) {
      checkpoints.taskStarted(RUN_ID, SESSION_ID, session, 42_000L);
      // 只登记 PRE_TOOL（模拟 execute() 已进入、结果永远没回来），不登记 POST。
      checkpoints.preTool(
          RUN_ID,
          "call-write",
          "write_file",
          "{\"path\":\"a.txt\"}",
          ToolExecutionAttributes.WRITE_SERIAL);
    }

    // 重启后的取消路径：把「在外」的调用统一改判 UNKNOWN。
    checkpoints.finish(RUN_ID, CheckpointKind.CANCEL, CheckpointTerminalPhase.CANCELLED);

    CheckpointPayload snapshot =
        CheckpointPayloadCodec.decode(store.latest(RUN_ID).orElseThrow().payloadJson());
    assertThat(snapshot.callsNeedingVerification())
        .singleElement()
        .satisfies(
            action -> {
              assertThat(action.toolCallId()).isEqualTo("call-write");
              assertThat(action.sideEffect()).isEqualTo(ToolActionSideEffect.FILE_WRITE);
              assertThat(action.outcome()).isEqualTo(ToolActionOutcome.UNKNOWN);
            });
  }

  private ToolExecutor newToolExecutor(RunCheckpointService service) {
    ToolCatalog catalog =
        new ToolCatalog() {
          @Override
          public List<SableTool> toolsFor(com.sableos.core.profile.Profile profile) {
            return List.of(readFile(), writeFile());
          }

          @Override
          public SableTool find(String name) {
            if ("read_file".equals(name)) {
              return readFile();
            }
            if ("write_file".equals(name)) {
              return writeFile();
            }
            if ("run_tests".equals(name)) {
              return tests();
            }
            return null;
          }
        };
    return new ToolExecutor(
        catalog,
        new NoopAuditor(),
        new SensitiveDataSanitizer(List.of()),
        null,
        null,
        null,
        null,
        null,
        Clock.fixed(NOW, ZoneOffset.UTC),
        null,
        null,
        null,
        null,
        null,
        service);
  }

  private SableTool readFile() {
    return new StubTool(
        "read_file", ToolExecutionAttributes.READ_ONLY_SERIAL, readExecutions, "文件内容");
  }

  private SableTool writeFile() {
    return new StubTool("write_file", ToolExecutionAttributes.WRITE_SERIAL, writeExecutions, "已写入");
  }

  private SableTool tests() {
    return new StubTool(
        "run_tests", ToolExecutionAttributes.WRITE_SERIAL, new AtomicInteger(), "测试通过");
  }

  private static RunContext context(String runId) {
    RunContext context =
        new RunContext(
            runId,
            null,
            SESSION_ID,
            "web_stream",
            com.sableos.core.run.RunMode.NORMAL,
            NOW.plusSeconds(60),
            new com.sableos.core.run.CancellationToken(),
            (type, payload) -> null);
    // 显式授权本次用到的三个工具：授权服务缺席时按 RunContext 的 grant 派生，不需要 Profile 上下文。
    context.toolGrant(
        new com.sableos.core.tool.ToolGrant(
            java.util.Set.of("read_file", "write_file", "run_tests"),
            java.util.Set.of(),
            java.util.Set.of(),
            java.util.Set.of()));
    return context;
  }

  private static final class StubTool implements SableTool {
    private final String name;
    private final ToolExecutionAttributes attributes;
    private final AtomicInteger executions;
    private final String content;

    private StubTool(
        String name, ToolExecutionAttributes attributes, AtomicInteger executions, String content) {
      this.name = name;
      this.attributes = attributes;
      this.executions = executions;
      this.content = content;
    }

    @Override
    public String getName() {
      return name;
    }

    @Override
    public String getDescription() {
      return name;
    }

    @Override
    public String getInputSchema() {
      return "{\"type\":\"object\"}";
    }

    @Override
    public ToolExecutionAttributes executionAttributes() {
      return attributes;
    }

    @Override
    public ToolResult execute(JsonNode input) {
      executions.incrementAndGet();
      return ToolResult.success(content);
    }
  }

  /** 只关心「有没有真的执行」：审计写入全部丢弃，但记下未执行模式以证明拦截口径。 */
  private static final class NoopAuditor implements ToolInvocationAuditor {
    private final List<String> notExecutedModes = new ArrayList<>();

    @Override
    public void record(
        String sessionId,
        String toolName,
        String inputJson,
        String resultJson,
        boolean success,
        String errorMessage,
        long durationMs) {}

    @Override
    public void record(
        String sessionId,
        String runId,
        String toolCallId,
        String toolName,
        String inputJson,
        String resultJson,
        boolean success,
        String errorMessage,
        ToolExecutionMode executionMode,
        long durationMs) {
      if (executionMode != null && executionMode != ToolExecutionMode.REAL) {
        notExecutedModes.add(executionMode.name() + ":" + toolCallId);
      }
    }
  }

  /** 只实现快照服务真正用到的几条。 */
  private static final class StubStore implements RunCheckpointStore {
    private final List<RunCheckpoint> rows = new ArrayList<>();

    @Override
    public synchronized boolean append(RunCheckpoint checkpoint) {
      Optional<RunCheckpoint> latest =
          rows.stream()
              .filter(row -> row.runId().equals(checkpoint.runId()))
              .max(Comparator.comparingLong(RunCheckpoint::version));
      if (latest.isPresent()) {
        if (latest.get().status() == CheckpointStatus.COMPLETE) {
          return false;
        }
        if (checkpoint.version() <= latest.get().version()) {
          return false;
        }
      }
      rows.add(checkpoint);
      return true;
    }

    @Override
    public synchronized Optional<RunCheckpoint> findLatestByRunId(String runId) {
      return latest(runId);
    }

    synchronized Optional<RunCheckpoint> latest(String runId) {
      return rows.stream()
          .filter(row -> row.runId().equals(runId))
          .max(Comparator.comparingLong(RunCheckpoint::version));
    }

    @Override
    public synchronized List<RunCheckpoint> findLatestBySessionId(String sessionId) {
      return rows.stream().filter(row -> row.sessionId().equals(sessionId)).toList();
    }
  }
}
