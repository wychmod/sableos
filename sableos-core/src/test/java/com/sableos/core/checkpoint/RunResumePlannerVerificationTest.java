package com.sableos.core.checkpoint;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.checkpoint.verify.ResumeReasonCodes;
import com.sableos.core.checkpoint.verify.ResumeVerdict;
import com.sableos.core.checkpoint.verify.ResumeVerifier;
import com.sableos.core.checkpoint.verify.VerifierCheck;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.run.RunStore;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.core.tool.ToolExecutionAttributes;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 058 × 057：恢复入口按核对结论放行或拒绝。
 *
 * <p>核对器本身已在 {@code verify} 包里单测；这里只钉住接线：拒绝必须变成带原因码的 {@link RunResumePlanner.Rejected}（CLI
 * 据此非零退出并打印原因）， 通过则把「缺结果」的调用标识一路带到恢复计划里。
 */
class RunResumePlannerVerificationTest {

  private static final String RUN_ID = "run_058";
  private static final String SESSION_ID = "cli:alice:default";
  private static final String AGENT = "default";
  private static final Instant NOW = Instant.parse("2026-12-13T10:00:00Z");

  private RunCheckpointService service;
  private SessionManager sessionManager;
  private ProfileRegistry registry;
  private Session session;

  @BeforeEach
  void setUp() {
    InMemoryRunCheckpointStore store = new InMemoryRunCheckpointStore();
    service =
        new RunCheckpointService(
            store,
            null,
            null,
            new SensitiveDataSanitizer(List.of()),
            Clock.fixed(NOW, ZoneOffset.UTC),
            null);
    session = new Session(SESSION_ID, AGENT, "cli", "alice");
    session.appendUserMessage("读文件后继续");
    registry = new ProfileRegistry();
    registry.register(
        new Profile(
            AGENT,
            "默认 Agent",
            new Profile.Identity(AGENT, "你是助手。"),
            new Profile.ProviderRef("mock", "small-window", null),
            List.of("read_file", "write_file"),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            new Profile.Settings(10, 20)));
    sessionManager = new StubSessionManager(session);
  }

  @Test
  @DisplayName("核对拦截 → 计划被拒绝，原因码与「影响范围 / 核对方法」原样带出")
  void blockedVerdictRejectsPlan() {
    service.taskStarted(RUN_ID, SESSION_ID, session, 30_000L);
    service.preTool(
        session, RUN_ID, "call-n1", "notify", "{\"url\":\"https://x\"}", writeAttributes());

    RunResumePlanner.Result result = planner(blockedVerifier()).plan(RUN_ID);

    assertThat(result).isInstanceOf(RunResumePlanner.Rejected.class);
    RunResumePlanner.Rejected rejected = (RunResumePlanner.Rejected) result;
    assertThat(rejected.code()).isEqualTo(ResumeReasonCodes.AMBIGUOUS_NOTIFY);
    assertThat(rejected.message()).contains("影响范围：", "核对方法：");
  }

  @Test
  @DisplayName("核对通过 → 计划携带缺结果调用，恢复侧据此补中断说明")
  void passVerdictCarriesUnconfirmedCalls() {
    service.taskStarted(RUN_ID, SESSION_ID, session, 30_000L);
    service.preTool(
        session, RUN_ID, "call-r1", "read_file", "{\"path\":\"a.txt\"}", readAttributes());

    RunResumePlanner.Result result = planner(passVerifier(Set.of("call-r1"))).plan(RUN_ID);

    assertThat(result).isInstanceOf(RunResumePlanner.Planned.class);
    RunResumePlanner.Planned plan = (RunResumePlanner.Planned) result;
    assertThat(plan.unconfirmedToolCallIds()).containsExactly("call-r1");
    assertThat(plan.pendingVerificationCount()).isZero();
  }

  @Test
  @DisplayName("057 的默认校验不被 058 影响：没有核对器时行为不变")
  void defaultPreflightStillWorks() {
    service.taskStarted(RUN_ID, SESSION_ID, session, 30_000L);

    RunResumePlanner.Result result = planner(null).plan(RUN_ID);

    assertThat(result).isInstanceOf(RunResumePlanner.Planned.class);
    assertThat(((RunResumePlanner.Planned) result).unconfirmedToolCallIds()).isEmpty();
  }

  // ---------------------------------------------------------------- 夹具

  private RunResumePlanner planner(ResumeVerifier verifier) {
    ResumePreflight preflight =
        verifier == null ? new DefaultResumePreflight() : new VerifyingResumePreflight(verifier);
    return new RunResumePlanner(
        registry,
        sessionManager,
        new StubRunStore(record()),
        service,
        preflight,
        new SensitiveDataSanitizer(List.of()),
        Clock.fixed(NOW, ZoneOffset.UTC));
  }

  private static ResumeVerifier blockedVerifier() {
    return context ->
        new ResumeVerdict.Blocked(
            ResumeReasonCodes.AMBIGUOUS_NOTIFY,
            "通知已发出但回执丢失",
            "消息可能已经送达，重发会造成重复通知",
            "请到目标渠道核对是否已收到该消息；确认后重新发起恢复",
            List.of(
                new VerifierCheck(
                    "工具动作与结果", VerifierCheck.Status.BLOCKED, ResumeReasonCodes.AMBIGUOUS_NOTIFY)),
            1);
  }

  private static ResumeVerifier passVerifier(Set<String> unconfirmed) {
    return context -> new ResumeVerdict.Pass(List.of(), 0, List.of(), unconfirmed);
  }

  private static ToolExecutionAttributes readAttributes() {
    return ToolExecutionAttributes.READ_ONLY_SERIAL;
  }

  private static ToolExecutionAttributes writeAttributes() {
    return ToolExecutionAttributes.EXTERNAL_NOTIFY_SERIAL;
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

  private static final class StubSessionManager implements SessionManager {

    private final Session session;

    private StubSessionManager(Session session) {
      this.session = session;
    }

    @Override
    public Optional<Session> get(String sessionId) {
      return session.id().equals(sessionId) ? Optional.of(session) : Optional.empty();
    }

    @Override
    public Session getOrCreate(String channel, String userId, String profileName) {
      return session;
    }

    @Override
    public void save(Session value) {}

    @Override
    public boolean archive(String sessionId) {
      return false;
    }

    @Override
    public List<Session> listRecent(int limit, String status) {
      return List.of();
    }
  }

  private static final class StubRunStore implements RunStore {

    private final RunRecord record;

    private StubRunStore(RunRecord record) {
      this.record = record;
    }

    @Override
    public void insert(RunRecord row) {}

    @Override
    public Optional<RunRecord> findById(String runId) {
      return record.runId().equals(runId) ? Optional.of(record) : Optional.empty();
    }

    @Override
    public boolean markRunning(String runId, Instant startedAt) {
      return false;
    }

    @Override
    public boolean transitionToTerminal(
        String runId,
        RunStatus terminalStatus,
        String terminalReason,
        String errorMessage,
        boolean partialOutputIncomplete,
        long lastSeq,
        Instant finishedAt) {
      return false;
    }

    @Override
    public void noteProgress(String runId, long lastSeq, boolean partialOutputIncomplete) {}

    @Override
    public int reconcileOrphanedRuns(Instant now, String terminalReason, String errorMessage) {
      return 0;
    }
  }
}
