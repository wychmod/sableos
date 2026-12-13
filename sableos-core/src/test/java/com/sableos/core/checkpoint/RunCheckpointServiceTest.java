package com.sableos.core.checkpoint;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.session.Session;
import com.sableos.core.tool.ToolExecutionAttributes;
import com.sableos.core.tool.ToolResult;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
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
}
