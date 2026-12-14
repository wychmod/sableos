package com.sableos.core.checkpoint.verify;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.checkpoint.CheckpointKind;
import com.sableos.core.checkpoint.CheckpointPayload;
import com.sableos.core.checkpoint.CheckpointPayloadCodec;
import com.sableos.core.checkpoint.CheckpointStatus;
import com.sableos.core.checkpoint.ResumeContext;
import com.sableos.core.checkpoint.ResumePreflight;
import com.sableos.core.checkpoint.ResumeState;
import com.sableos.core.checkpoint.RunCheckpoint;
import com.sableos.core.checkpoint.RunCheckpointService;
import com.sableos.core.checkpoint.RunCheckpointStore;
import com.sableos.core.checkpoint.ToolActionOutcome;
import com.sableos.core.checkpoint.ToolActionSideEffect;
import com.sableos.core.checkpoint.ToolActionState;
import com.sableos.core.checkpoint.VerifyingResumePreflight;
import com.sableos.core.filechange.InMemoryFileChangeStore;
import com.sableos.core.filechange.TaskWorkspace;
import com.sableos.core.profile.Profile;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.session.Session;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolAuthorizationService;
import com.sableos.core.tool.ToolCatalog;
import com.sableos.core.tool.ToolResult;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 058：核对本身必须是只读且幂等的。
 *
 * <p>「恢复前核对」会被恢复入口、只读端点以及用户的重复尝试各调用一次。只要其中任何一次顺手写了快照、改了变更记录或触发了工具，
 * 「核对」就变成了副作用，后面的成功恢复将基于一份被核对改过的现场。这里用真实快照服务与真实变更存储钉住：多次核对前后，两处存储逐字节不变，工具零执行。
 */
class ResumeVerificationIdempotencyTest {

  private static final String RUN_ID = "run_058";
  private static final String SESSION_ID = "cli:alice:default";
  private static final String AGENT = "default";
  private static final Instant NOW = Instant.parse("2026-12-13T10:00:00Z");

  @Test
  @DisplayName("重复核对不写快照、不改变更记录、不执行工具")
  void repeatedVerificationHasNoSideEffects() {
    RecordingCheckpointStore store = new RecordingCheckpointStore();
    RunCheckpointService service =
        new RunCheckpointService(
            store,
            null,
            null,
            new SensitiveDataSanitizer(List.of()),
            Clock.fixed(NOW, ZoneOffset.UTC),
            null);
    Session session = new Session(SESSION_ID, AGENT, "cli", "alice");
    session.appendUserMessage("改文件");
    service.taskStarted(RUN_ID, SESSION_ID, session, 30_000L);
    service.preTool(session, RUN_ID, "call-r1", "read_file", "{}", readOnlyAttributes());
    service.postToolResult(
        session, RUN_ID, "call-r1", "read_file", ToolResult.success("内容"), readOnlyAttributes());
    List<RunCheckpoint> snapshotsBefore = store.rows;
    String payloadBefore = store.latestPayload();
    InMemoryFileChangeStore changes = new InMemoryFileChangeStore();

    AtomicInteger executions = new AtomicInteger();
    ResumeVerdict first = verifier(changes, executions).verify(context(service));
    ResumeVerdict second = verifier(changes, executions).verify(context(service));

    assertThat(second).isEqualTo(first);
    assertThat(executions.get()).isZero();
    assertThat(store.rows).isEqualTo(snapshotsBefore);
    assertThat(store.latestPayload()).isEqualTo(payloadBefore);
    assertThat(changes.findByRunIdOrderBySeqAsc(RUN_ID)).isEmpty();
  }

  @Test
  @DisplayName("核对结论经 VerifyingResumePreflight 翻译：通过带明细，拦截带影响范围与核对方法")
  void preflightTranslatesVerdict() {
    CheckpointPayload payload = payloadWithReadOnlyCall();
    RunCheckpoint checkpoint = checkpoint(payload);
    ResumeContext passContext = context(payload, checkpoint);

    ResumePreflight.Decision passed =
        new VerifyingResumePreflight(
                context ->
                    new ResumeVerdict.Pass(List.of(), 0, List.of(), java.util.Set.of("call-r1")))
            .check(passContext);
    assertThat(passed.passed()).isTrue();
    assertThat(passed.verdict()).isInstanceOf(ResumeVerdict.Pass.class);

    ResumePreflight.Decision blocked =
        new VerifyingResumePreflight(
                context ->
                    new ResumeVerdict.Blocked(
                        ResumeReasonCodes.AMBIGUOUS_NOTIFY,
                        "回执丢了",
                        "可能已送达",
                        "去目标渠道核对",
                        List.of(),
                        1))
            .check(passContext);
    assertThat(blocked.passed()).isFalse();
    assertThat(blocked.reasonCode()).isEqualTo(ResumeReasonCodes.AMBIGUOUS_NOTIFY);
    assertThat(blocked.detail()).contains("影响范围：", "核对方法：", "可能已送达", "去目标渠道核对");
  }

  @Test
  @DisplayName("没有核对器时如实拒绝，而不是放行")
  void missingVerifierIsRejected() {
    ResumePreflight.Decision decision =
        new VerifyingResumePreflight(null).check(context(payloadWithReadOnlyCall()));

    assertThat(decision.passed()).isFalse();
    assertThat(decision.reasonCode()).isEqualTo(ResumeReasonCodes.RESUME_UNAVAILABLE);
  }

  // ---------------------------------------------------------------- 夹具

  private static DefaultResumeVerifier verifier(
      InMemoryFileChangeStore changes, AtomicInteger executions) {
    return new DefaultResumeVerifier(
        context -> {
          CheckpointPayload payload = context.payload();
          return new VerificationFacts(
              context,
              record(),
              new Session(SESSION_ID, AGENT, "cli", "alice"),
              profile(),
              (TaskWorkspace) null,
              com.sableos.core.tool.ToolGrant.fromProfile(profile()),
              changes.findByRunIdOrderBySeqAsc(RUN_ID),
              List.of(),
              List.of(),
              true,
              true,
              true,
              true,
              true);
        },
        List.of(
            new SnapshotIntegrityChecker(),
            new PermissionChecker(authorizationService(executions), ResumeTargetGuard.ALLOW_ALL),
            new ConfigFingerprintChecker(),
            new WorkspaceChecker(),
            new SubtaskChecker(),
            new TodoStateChecker(),
            new ToolActionChecker(path -> Optional.empty())));
  }

  private static ToolAuthorizationService authorizationService(AtomicInteger executions) {
    ToolCatalog catalog =
        new ToolCatalog() {
          @Override
          public List<SableTool> toolsFor(Profile profile) {
            return List.of();
          }

          @Override
          public SableTool find(String name) {
            return new SableTool() {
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
              public ToolResult execute(com.fasterxml.jackson.databind.JsonNode input) {
                executions.incrementAndGet();
                return ToolResult.success("ok");
              }
            };
          }
        };
    return new ToolAuthorizationService.ToolAuthorizationServiceImpl(catalog);
  }

  private static com.sableos.core.tool.ToolExecutionAttributes readOnlyAttributes() {
    return com.sableos.core.tool.ToolExecutionAttributes.READ_ONLY_SERIAL;
  }

  private static Profile profile() {
    return new Profile(
        AGENT,
        "默认 Agent",
        new Profile.Identity(AGENT, "你是助手。"),
        new Profile.ProviderRef("mock", "small-window", null),
        List.of("read_file"),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(10, 20));
  }

  private static RunRecord record() {
    return new RunRecord(
        RUN_ID,
        SESSION_ID,
        null,
        AGENT,
        "cli_resume",
        RunMode.NORMAL,
        "alice",
        "trace-1",
        RunStatus.FAILED,
        "INTERRUPTED",
        "进程重启",
        false,
        0L,
        NOW,
        NOW,
        NOW.plusSeconds(60),
        NOW,
        NOW);
  }

  private static CheckpointPayload payloadWithReadOnlyCall() {
    return new CheckpointPayload(
        CheckpointPayload.CURRENT_SCHEMA_VERSION,
        new CheckpointPayload.OriginalTask(10, "sha", "读文件"),
        2,
        1,
        "[]",
        false,
        List.of(),
        List.of(),
        List.of(),
        List.of(
            new ToolActionState(
                "call-r1", "read_file", ToolActionSideEffect.NONE, ToolActionOutcome.UNKNOWN)),
        30_000L,
        null,
        null,
        false,
        null);
  }

  private static RunCheckpoint checkpoint(CheckpointPayload payload) {
    return new RunCheckpoint(
        "ckp-1",
        RUN_ID,
        SESSION_ID,
        2L,
        CheckpointKind.PRE_TOOL,
        CheckpointStatus.RUNNING,
        null,
        CheckpointPayloadCodec.encode(payload),
        NOW);
  }

  private static ResumeContext context(RunCheckpointService service) {
    RunCheckpoint latest = service.latest(RUN_ID).orElseThrow();
    CheckpointPayload payload = CheckpointPayloadCodec.decode(latest.payloadJson());
    return new ResumeContext(
        RUN_ID,
        SESSION_ID,
        AGENT,
        latest,
        ResumeState.UNKNOWN,
        payload,
        service.pendingVerification(RUN_ID));
  }

  private static ResumeContext context(CheckpointPayload payload) {
    return context(payload, checkpoint(payload));
  }

  private static ResumeContext context(CheckpointPayload payload, RunCheckpoint checkpoint) {
    return new ResumeContext(
        RUN_ID, SESSION_ID, AGENT, checkpoint, ResumeState.UNKNOWN, payload, List.of());
  }

  /** 只记录、不改变行为的快照存储（生产实现只在恢复成功后才写收尾快照）。 */
  private static final class RecordingCheckpointStore implements RunCheckpointStore {

    private List<RunCheckpoint> rows = List.of();

    @Override
    public boolean append(RunCheckpoint checkpoint) {
      java.util.List<RunCheckpoint> next = new java.util.ArrayList<>(rows);
      next.add(checkpoint);
      rows = List.copyOf(next);
      return true;
    }

    @Override
    public Optional<RunCheckpoint> findLatestByRunId(String runId) {
      return rows.stream()
          .filter(row -> runId.equals(row.runId()))
          .max(java.util.Comparator.comparingLong(RunCheckpoint::version));
    }

    @Override
    public List<RunCheckpoint> findLatestBySessionId(String sessionId) {
      return rows.stream().filter(row -> sessionId.equals(row.sessionId())).toList();
    }

    @Override
    public long nextVersion(String runId) {
      return rows.stream()
              .filter(row -> runId.equals(row.runId()))
              .mapToLong(RunCheckpoint::version)
              .max()
              .orElse(0L)
          + 1L;
    }

    private String latestPayload() {
      return rows.stream()
          .max(java.util.Comparator.comparingLong(RunCheckpoint::version))
          .map(RunCheckpoint::payloadJson)
          .orElse(null);
    }
  }
}
