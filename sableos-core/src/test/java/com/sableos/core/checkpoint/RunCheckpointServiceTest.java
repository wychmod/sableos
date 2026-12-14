package com.sableos.core.checkpoint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sableos.core.run.CancellationToken;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunMode;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.session.Session;
import com.sableos.core.tool.ToolExecutionAttributes;
import com.sableos.core.tool.ToolGrant;
import com.sableos.core.tool.ToolResult;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 057：快照写入时机、版本推进、终态优先与脱敏口径。 */
class RunCheckpointServiceTest {

  private static final String RUN_ID = "run_057";
  private static final String SESSION_ID = "sess_057";
  private static final Instant NOW = Instant.parse("2026-12-13T10:00:00Z");

  private InMemoryRunCheckpointStore store;
  private RunCheckpointService service;
  private Session session;

  @BeforeEach
  void setUp() {
    store = new InMemoryRunCheckpointStore();
    service =
        new RunCheckpointService(
            store,
            null,
            null,
            new SensitiveDataSanitizer(List.of()),
            Clock.fixed(NOW, ZoneOffset.UTC),
            null);
    session = new Session(SESSION_ID, "default", "web", "user-1");
    session.appendUserMessage("读文件，改文件，跑测试");
  }

  @Test
  @DisplayName("任务开始写 TASK_START，会话标识取自登记而不是 runId")
  void taskStartRecordsSessionId() {
    service.taskStarted(RUN_ID, SESSION_ID, session, 42_000L);

    RunCheckpoint latest = service.latest(RUN_ID).orElseThrow();
    assertThat(latest.kind()).isEqualTo(CheckpointKind.TASK_START);
    assertThat(latest.status()).isEqualTo(CheckpointStatus.RUNNING);
    assertThat(latest.sessionId()).isEqualTo(SESSION_ID);
    assertThat(latest.version()).isEqualTo(1L);

    CheckpointPayload payload = CheckpointPayloadCodec.decode(latest.payloadJson());
    assertThat(payload.remainingActiveBudgetMs()).isEqualTo(42_000L);
    assertThat(payload.messageCount()).isEqualTo(1);
    assertThat(payload.originalTask().preview()).contains("读文件");
  }

  @Test
  @DisplayName("工具前 / 工具后各写一份，已确认结果从内存账本搬到快照")
  void preAndPostToolResultTrackConfirmation() {
    service.taskStarted(RUN_ID, SESSION_ID, session, 60_000L);
    service.preTool(
        RUN_ID,
        "call-1",
        "write_file",
        "{\"path\":\"/tmp/a\"}",
        ToolExecutionAttributes.WRITE_SERIAL);

    assertThat(service.isConfirmed(RUN_ID, "call-1")).isFalse();
    CheckpointPayload pre =
        CheckpointPayloadCodec.decode(service.latest(RUN_ID).orElseThrow().payloadJson());
    assertThat(pre.pendingToolCalls()).hasSize(1);
    assertThat(pre.toolActions())
        .singleElement()
        .satisfies(
            action -> {
              assertThat(action.toolCallId()).isEqualTo("call-1");
              assertThat(action.outcome()).isEqualTo(ToolActionOutcome.UNKNOWN);
              assertThat(action.sideEffect()).isEqualTo(ToolActionSideEffect.FILE_WRITE);
              assertThat(action.needsVerification()).isTrue();
            });

    session.appendToolResult("call-1", "write_file", ToolResult.success("ok"));
    service.postToolResult(
        RUN_ID,
        "call-1",
        "write_file",
        ToolResult.success("ok"),
        ToolExecutionAttributes.WRITE_SERIAL);

    assertThat(service.isConfirmed(RUN_ID, "call-1")).isTrue();
    RunCheckpoint latest = service.latest(RUN_ID).orElseThrow();
    assertThat(latest.kind()).isEqualTo(CheckpointKind.POST_TOOL_RESULT);
    CheckpointPayload post = CheckpointPayloadCodec.decode(latest.payloadJson());
    assertThat(post.confirmedResults())
        .singleElement()
        .satisfies(
            result -> {
              assertThat(result.toolCallId()).isEqualTo("call-1");
              assertThat(result.success()).isTrue();
            });
    assertThat(post.callsNeedingVerification()).isEmpty();
  }

  @Test
  @DisplayName("收尾把已派发未回填的调用标 UNKNOWN，并拒绝此后的 RUNNING 写入")
  void finishMarksUnresolvedAndSealsChain() {
    service.taskStarted(RUN_ID, SESSION_ID, session, 60_000L);
    service.preTool(
        RUN_ID,
        "call-1",
        "write_file",
        "{\"path\":\"/tmp/a\"}",
        ToolExecutionAttributes.WRITE_SERIAL);

    assertThat(service.finish(RUN_ID, CheckpointKind.CANCEL, CheckpointTerminalPhase.CANCELLED))
        .isTrue();

    RunCheckpoint terminal = service.latest(RUN_ID).orElseThrow();
    assertThat(terminal.status()).isEqualTo(CheckpointStatus.COMPLETE);
    assertThat(terminal.terminalPhase()).isEqualTo(CheckpointTerminalPhase.CANCELLED);
    CheckpointPayload payload = CheckpointPayloadCodec.decode(terminal.payloadJson());
    assertThat(payload.callsNeedingVerification())
        .singleElement()
        .satisfies(
            action -> {
              assertThat(action.toolCallId()).isEqualTo("call-1");
              assertThat(action.outcome()).isEqualTo(ToolActionOutcome.UNKNOWN);
            });

    // FR-013：终态之后迟到的过程快照必须被存储层拒绝，不能覆盖结论。
    service.taskStarted(RUN_ID, SESSION_ID, session, 60_000L);
    assertThat(service.latest(RUN_ID).orElseThrow().version()).isEqualTo(terminal.version());
  }

  @Test
  @DisplayName("重复收尾保持既有结论，不写第二条 COMPLETE")
  void secondFinishKeepsFirstConclusion() {
    service.taskStarted(RUN_ID, SESSION_ID, session, 60_000L);

    assertThat(service.finish(RUN_ID, CheckpointKind.CANCEL, CheckpointTerminalPhase.CANCELLED))
        .isTrue();
    long versionAfterCancel = service.latest(RUN_ID).orElseThrow().version();

    assertThat(service.finish(RUN_ID, CheckpointKind.TERMINAL, CheckpointTerminalPhase.COMPLETED))
        .isTrue();
    assertThat(service.latest(RUN_ID).orElseThrow().version()).isEqualTo(versionAfterCancel);
    assertThat(service.latest(RUN_ID).orElseThrow().terminalPhase())
        .isEqualTo(CheckpointTerminalPhase.CANCELLED);
  }

  @Test
  @DisplayName("载荷不承载原任务原文，只留长度 / 指纹 / 预览")
  void payloadNeverCarriesRawTask() throws Exception {
    String secretTask = "请把 api_key=sk-live-1234567890 写进配置";
    session = new Session(SESSION_ID, "default", "web", "user-1");
    session.appendUserMessage(secretTask);

    service.taskStarted(RUN_ID, SESSION_ID, session, 60_000L);

    String payloadJson = service.latest(RUN_ID).orElseThrow().payloadJson();
    assertThat(payloadJson).doesNotContain("sk-live-1234567890");
    CheckpointPayload payload = CheckpointPayloadCodec.decode(payloadJson);
    assertThat(payload.originalTask().length()).isEqualTo(secretTask.length());
    assertThat(payload.originalTask().sha256())
        .isEqualTo(RunCheckpointCollector.sha256(secretTask));
  }

  @Test
  @DisplayName("未装配存储时全部写入静默跳过，不抛异常")
  void disabledServiceIsSilent() {
    RunCheckpointService disabled =
        new RunCheckpointService(null, null, null, null, Clock.systemUTC(), null);
    assertThat(disabled.enabled()).isFalse();

    disabled.taskStarted(RUN_ID, SESSION_ID, session, 1_000L);
    disabled.preTool(RUN_ID, "call-1", "read_file", "{}", null);

    assertThat(disabled.latest(RUN_ID)).isEmpty();
    assertThat(disabled.finish(RUN_ID, CheckpointKind.TERMINAL, CheckpointTerminalPhase.COMPLETED))
        .isFalse();
    assertThat(disabled.isConfirmed(RUN_ID, "call-1")).isFalse();
  }

  @Test
  @DisplayName("非收尾 kind 传入 finish 直接拒绝")
  void finishRejectsNonTerminalKind() {
    service.taskStarted(RUN_ID, SESSION_ID, session, 60_000L);

    org.assertj.core.api.Assertions.assertThatThrownBy(
            () ->
                service.finish(RUN_ID, CheckpointKind.PRE_TOOL, CheckpointTerminalPhase.COMPLETED))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  @DisplayName("markResumed 在原运行链上封口，之后的恢复看到 COMPLETE")
  void markResumedSealsOriginalChain() {
    service.taskStarted(RUN_ID, SESSION_ID, session, 60_000L);
    service.preTool(
        RUN_ID,
        "call-1",
        "write_file",
        "{\"path\":\"/tmp/a\"}",
        ToolExecutionAttributes.WRITE_SERIAL);

    assertThat(service.markResumed(RUN_ID, "run_new")).isTrue();

    RunCheckpoint sealed = service.latest(RUN_ID).orElseThrow();
    assertThat(sealed.status()).isEqualTo(CheckpointStatus.COMPLETE);
    assertThat(sealed.terminalPhase()).isEqualTo(CheckpointTerminalPhase.FAILED);
    assertThat(service.resumedBy(RUN_ID)).contains("run_new");
    assertThat(ResumeState.of(sealed)).isEqualTo(ResumeState.NOT_RESUMABLE);
    // 第二个恢复即使同样先通过了只读 plan()，也必须在这里输掉认领。
    assertThat(service.markResumed(RUN_ID, "run_other")).isFalse();
    assertThat(service.resumedBy(RUN_ID)).contains("run_new");
  }

  @Test
  @DisplayName("两个进程共享同一存储时，只有一个恢复能赢下持久化认领")
  void markResumedOnlyOneServiceWinsSharedStoreClaim() throws Exception {
    BarrierRunCheckpointStore sharedStore = new BarrierRunCheckpointStore();
    RunCheckpointService first =
        new RunCheckpointService(
            sharedStore,
            null,
            null,
            new SensitiveDataSanitizer(List.of()),
            Clock.fixed(NOW, ZoneOffset.UTC),
            null);
    RunCheckpointService second =
        new RunCheckpointService(
            sharedStore,
            null,
            null,
            new SensitiveDataSanitizer(List.of()),
            Clock.fixed(NOW, ZoneOffset.UTC),
            null);
    first.taskStarted(RUN_ID, SESSION_ID, session, 60_000L);

    ExecutorService callers = Executors.newFixedThreadPool(2);
    try {
      Future<Boolean> firstClaim = callers.submit(() -> first.markResumed(RUN_ID, "run_first"));
      Future<Boolean> secondClaim = callers.submit(() -> second.markResumed(RUN_ID, "run_second"));

      assertThat(List.of(firstClaim.get(), secondClaim.get()))
          .containsExactlyInAnyOrder(true, false);
    } finally {
      callers.shutdownNow();
    }

    RunCheckpoint sealed = sharedStore.findLatestByRunId(RUN_ID).orElseThrow();
    assertThat(sealed.status()).isEqualTo(CheckpointStatus.COMPLETE);
  }

  @Test
  @DisplayName("版本冲突后收尾快照重新取号并落库，不丢 COMPLETE")
  void terminalSnapshotRetriesWithFreshVersion() {
    ConflictOnceStore conflictStore = new ConflictOnceStore();
    service =
        new RunCheckpointService(
            conflictStore,
            null,
            null,
            new SensitiveDataSanitizer(List.of()),
            Clock.fixed(NOW, ZoneOffset.UTC),
            null);
    service.taskStarted(RUN_ID, SESSION_ID, session, 60_000L);

    assertThat(service.finish(RUN_ID, CheckpointKind.TERMINAL, CheckpointTerminalPhase.COMPLETED))
        .isTrue();

    RunCheckpoint latest = service.latest(RUN_ID).orElseThrow();
    assertThat(latest.status()).isEqualTo(CheckpointStatus.COMPLETE);
    assertThat(latest.terminalPhase()).isEqualTo(CheckpointTerminalPhase.COMPLETED);
    // task-start v1、对手写入的 v2、重试后真正落库的 COMPLETE v3。
    assertThat(latest.version()).isEqualTo(3L);
  }

  @Test
  @DisplayName("快照记录本次运行实际生效的窄授权，而不是 Profile 全量")
  void snapshotPersistsEffectiveRunGrant() {
    ToolGrant narrow = new ToolGrant(Set.of("read_file"), Set.of(), Set.of(), Set.of());
    RunContext context =
        new RunContext(
            RUN_ID,
            null,
            SESSION_ID,
            "cli_run",
            RunMode.NORMAL,
            NOW.plusSeconds(60),
            new CancellationToken(),
            (type, payload) -> null);
    context.toolGrant(narrow);

    try (RunContext.Scope ignored = RunContext.open(context)) {
      service.taskStarted(RUN_ID, SESSION_ID, session, 60_000L);
    }

    CheckpointPayload payload =
        CheckpointPayloadCodec.decode(service.latest(RUN_ID).orElseThrow().payloadJson());
    assertThat(payload.toolGrant()).isEqualTo(narrow);
  }

  @Test
  @DisplayName("TASK_START 快照按 runId 读取运行上下文，不误取调用方的 RunContext")
  void taskStartReadsGrantFromOwnRunContext() {
    ToolGrant narrow = new ToolGrant(Set.of("read_file"), Set.of(), Set.of(), Set.of());
    RunContext context =
        new RunContext(
            RUN_ID,
            null,
            SESSION_ID,
            "delegation",
            RunMode.NORMAL,
            NOW.plusSeconds(60),
            new CancellationToken(),
            (type, payload) -> null);
    context.toolGrant(narrow);
    RunCoordinator coordinator = mock(RunCoordinator.class);
    when(coordinator.contextOrNull(RUN_ID)).thenReturn(context);
    service =
        new RunCheckpointService(
            store,
            null,
            coordinator,
            new SensitiveDataSanitizer(List.of()),
            Clock.fixed(NOW, ZoneOffset.UTC),
            null);

    service.taskStarted(RUN_ID, SESSION_ID, session, 60_000L);

    CheckpointPayload payload =
        CheckpointPayloadCodec.decode(service.latest(RUN_ID).orElseThrow().payloadJson());
    assertThat(payload.toolGrant()).isEqualTo(narrow);
  }

  @Test
  @DisplayName("旧快照没有运行授权：解码为 null，恢复侧按无从比较处理")
  void legacyPayloadWithoutGrantDecodesToNull() {
    CheckpointPayload legacy =
        new CheckpointPayload(
            2, null, 1, 0, "[]", false, List.of(), List.of(), List.of(), List.of(), 1_000L, null,
            null, false, null);

    CheckpointPayload decoded =
        CheckpointPayloadCodec.decode(CheckpointPayloadCodec.encode(legacy));

    assertThat(decoded.toolGrant()).isNull();
  }

  @Test
  @DisplayName("按会话列出的可恢复运行按最新快照倒序，且每个运行只出现一次")
  void listResumableDeduplicatesPerRun() {
    service.taskStarted(RUN_ID, SESSION_ID, session, 60_000L);
    service.preTool(RUN_ID, "call-1", "read_file", "{}", ToolExecutionAttributes.READ_ONLY_SERIAL);

    service.taskStarted("run_other", SESSION_ID, session, 60_000L);

    List<ResumableRun> rows = service.listResumable(SESSION_ID);
    assertThat(rows).extracting(ResumableRun::runId).containsExactlyInAnyOrder(RUN_ID, "run_other");
    assertThat(rows).allSatisfy(row -> assertThat(row.state()).isEqualTo(ResumeState.UNKNOWN));
  }

  /** 让前两个最新快照读取都拿到 RUNNING，再放行两个独立的服务实例去竞争持久化认领。 */
  private static final class BarrierRunCheckpointStore implements RunCheckpointStore {

    private final InMemoryRunCheckpointStore delegate = new InMemoryRunCheckpointStore();
    private final AtomicInteger initialReads = new AtomicInteger();
    private final CountDownLatch bothInitialReads = new CountDownLatch(2);

    @Override
    public boolean append(RunCheckpoint checkpoint) {
      return delegate.append(checkpoint);
    }

    @Override
    public Optional<RunCheckpoint> findLatestByRunId(String runId) {
      Optional<RunCheckpoint> latest = delegate.findLatestByRunId(runId);
      if (initialReads.incrementAndGet() <= 2) {
        bothInitialReads.countDown();
        try {
          if (!bothInitialReads.await(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("等待两个恢复同时读取 RUNNING 超时");
          }
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          throw new IllegalStateException("等待两个恢复同时读取 RUNNING 被中断", interrupted);
        }
      }
      return latest;
    }

    @Override
    public List<RunCheckpoint> findLatestBySessionId(String sessionId) {
      return delegate.findLatestBySessionId(sessionId);
    }

    @Override
    public long nextVersion(String runId) {
      return delegate.nextVersion(runId);
    }
  }

  /** 第一次 COMPLETE 写入先让对手占住同一版本并返回冲突，模拟并发 append。 */
  private static final class ConflictOnceStore implements RunCheckpointStore {

    private final InMemoryRunCheckpointStore delegate = new InMemoryRunCheckpointStore();
    private boolean conflicted;

    @Override
    public boolean append(RunCheckpoint checkpoint) {
      if (!conflicted && checkpoint.status() == CheckpointStatus.COMPLETE) {
        conflicted = true;
        delegate.append(
            new RunCheckpoint(
                "ckp-race",
                checkpoint.runId(),
                checkpoint.sessionId(),
                checkpoint.version(),
                CheckpointKind.PRE_TOOL,
                CheckpointStatus.RUNNING,
                null,
                "{}",
                checkpoint.createdAt()));
        return false;
      }
      return delegate.append(checkpoint);
    }

    @Override
    public Optional<RunCheckpoint> findLatestByRunId(String runId) {
      return delegate.findLatestByRunId(runId);
    }

    @Override
    public List<RunCheckpoint> findLatestBySessionId(String sessionId) {
      return delegate.findLatestBySessionId(sessionId);
    }

    @Override
    public long nextVersion(String runId) {
      return delegate.nextVersion(runId);
    }
  }
}
