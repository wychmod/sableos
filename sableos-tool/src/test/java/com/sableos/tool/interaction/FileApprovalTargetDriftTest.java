package com.sableos.tool.interaction;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.filechange.ApprovalBinding;
import com.sableos.core.interaction.ApprovalPreview;
import com.sableos.core.interaction.ExecutionOutcome;
import com.sableos.core.interaction.ExecutionPhase;
import com.sableos.core.interaction.InteractionPolicy;
import com.sableos.core.interaction.InteractionStatus;
import com.sableos.core.interaction.InteractionStore;
import com.sableos.core.interaction.InteractionType;
import com.sableos.core.interaction.ResolvedTarget;
import com.sableos.core.interaction.RunInteraction;
import com.sableos.core.interaction.RunSuspendException;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.run.CancellationToken;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunMode;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolCatalog;
import com.sableos.core.tool.ToolExecutionAttributes;
import com.sableos.core.tool.ToolExecutionMode;
import com.sableos.core.tool.ToolExecutor;
import com.sableos.core.tool.ToolInvocationAuditEntry;
import com.sableos.core.tool.ToolInvocationAuditor;
import com.sableos.core.tool.ToolResult;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 042 / TC-022-03：真实文件编辑审批在等待期间被外部修改后，批准原请求必须被拦下。
 *
 * <p>040 的 {@code ToolExecutorApprovalTest} 用假解析器返回另一个 {@link ResolvedTarget} 来制造漂移，
 * 覆盖的是「漂移判定」本身；本类补的是**真实链路**：真实临时文件、生产 {@link FileTargetVersionResolver}、 025 的规范绑定串（{@code
 * file:<实路径>@<写前哈希>#<diffSha>}）全部参与。
 *
 * <p>两者不可互相替代——夹具永远走不到「写前哈希随磁盘内容变化」这条分支，而那正是文件审批最常遇到的漂移形态： 另一个操作改了同一个文件，参数一个字都没变。
 *
 * <p><b>为什么不打 {@code @Tag("integration")}</b>：只用 {@code @TempDir} 与内存桩，无外部依赖， 打上 tag
 * 会被默认构建排除，回归就永远不跑了（022 的 {@code InteractionRestartReconciliationIT} 吃过这个亏）。
 */
class FileApprovalTargetDriftTest {

  private static final String SESSION = "s-042-drift";
  private static final String RUN_ID = "run-042-drift";
  private static final String EDIT_FILE = "edit_file";
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-11T00:00:00Z"), ZoneOffset.UTC);
  private static final ObjectMapper MAPPER = new ObjectMapper();

  /** 审批时磁盘上的内容。 */
  private static final String ORIGINAL = "line-1\nline-2\nline-3\n";

  /** 同长度外部修改：把 line-2 换掉，字节数不变。 */
  private static final String DRIFT_SAME_LENGTH = "line-1\nline-2\nline-X\n";

  /** 不同长度外部修改：多追加一行。 */
  private static final String DRIFT_DIFFERENT_LENGTH = "line-1\nline-2\nline-3\nline-4\n";

  @TempDir Path tempDir;

  private Path target;
  private RecordingCatalog catalog;
  private RecordingStore store;
  private RecordingAuditor auditor;

  @BeforeEach
  void setUp() throws IOException {
    target = tempDir.resolve("notes.txt");
    Files.writeString(target, ORIGINAL, StandardCharsets.UTF_8);
    catalog = new RecordingCatalog();
    store = new RecordingStore();
    auditor = new RecordingAuditor();
  }

  @Test
  @DisplayName("等待期间文件被同长度改写：批准原请求收 TARGET_DRIFT，零执行、零派发")
  void sameLengthDriftIsDeniedOnApproval() throws IOException {
    assertDriftDenied(ORIGINAL, DRIFT_SAME_LENGTH);
  }

  @Test
  @DisplayName("等待期间文件被不同长度改写：同样收 TARGET_DRIFT，零执行、零派发")
  void differentLengthDriftIsDeniedOnApproval() throws IOException {
    assertDriftDenied(ORIGINAL, DRIFT_DIFFERENT_LENGTH);
  }

  @Test
  @DisplayName("repromptOnTargetDrift=true：漂移改为发起新审批，新目标反映当前磁盘")
  void driftRepromptsWithFreshTargetWhenPolicyEnabled() throws IOException {
    ToolExecutor executor = executor(true);
    RunSuspendException first = suspend(executor, editCall("line-2", "line-TWO"));
    Files.writeString(target, DRIFT_DIFFERENT_LENGTH, StandardCharsets.UTF_8);

    RunInteraction approved = approvedInteractionFrom(first);
    RunSuspendException reprompt;
    try (RunContext.Scope ignored = RunContext.open(interactive(true))) {
      reprompt =
          expectSuspend(
              () -> executor.applyInteraction(SESSION, editCall("line-2", "line-TWO"), approved));
    }

    // 旧交互行仍以「目标漂移」收口——重审不是「没发生漂移」。
    assertThat(store.closes())
        .singleElement()
        .satisfies(
            close -> {
              assertThat(close.phase()).isEqualTo(ExecutionPhase.PRE_EXEC);
              assertThat(close.outcome()).isEqualTo(ExecutionOutcome.NONE);
              assertThat(close.reason()).isEqualTo("TARGET_DRIFT");
            });
    assertThat(store.dispatchingCalls()).isZero();
    assertThat(catalog.calls()).isZero();

    ResolvedTarget fresh = reprompt.resolvedTarget();
    assertThat(fresh).isNotNull();
    // 新目标按当前磁盘重算：写前哈希变了，所以绑定串必须与首次不同。
    assertThat(fresh.targetVersion()).isNotEqualTo(first.resolvedTarget().targetVersion());
    String driftedHash = hashOf(DRIFT_DIFFERENT_LENGTH);
    assertThat(ApprovalBinding.fromTargetVersionToken("req-new", fresh.targetVersion()))
        .hasValueSatisfying(
            binding -> assertThat(binding.approvedPreVersionHash()).isEqualTo(driftedHash));

    // FR-011：新审批的预览随新 requestId 刷新，且指纹与新绑定串的 # 分量一致。
    ApprovalPreview preview = approvalPreview(reprompt);
    assertThat(preview).isNotNull();
    assertThat(preview.diffFingerprint())
        .isEqualTo(
            ApprovalBinding.fromTargetVersionToken("req-new", fresh.targetVersion())
                .orElseThrow()
                .approvedDiffSha256());
  }

  // ---------------------------------------------------------------- 共用断言

  /** 一次完整的「挂起 → 改盘 → 批准原请求」，四种断言同源。 */
  private void assertDriftDenied(String approvalContent, String driftedContent) throws IOException {
    Files.writeString(target, approvalContent, StandardCharsets.UTF_8);
    ToolExecutor executor = executor(false);
    RunSuspendException signal = suspend(executor, editCall("line-2", "line-TWO"));
    RunInteraction approved = approvedInteractionFrom(signal);

    // 另一操作在等待期间改了文件（可能是同长度的字段替换，也可能整段重写）。
    Files.writeString(target, driftedContent, StandardCharsets.UTF_8);

    ToolResult result;
    try (RunContext.Scope ignored = RunContext.open(interactive(false))) {
      result = executor.applyInteraction(SESSION, editCall("line-2", "line-TWO"), approved);
    }

    // 1) 拒绝的原因是「目标漂移」，不是别的前置条件。
    assertThat(result.success()).isFalse();
    assertThat(result.errorMessage()).contains("审批目标已变化，拒绝执行");
    // 2) 交互行收口在这一态：人工已批准、执行前被拦。
    assertThat(store.closes())
        .singleElement()
        .satisfies(
            close -> {
              assertThat(close.requestId()).isEqualTo(approved.requestId());
              assertThat(close.phase()).isEqualTo(ExecutionPhase.PRE_EXEC);
              assertThat(close.outcome()).isEqualTo(ExecutionOutcome.NONE);
              assertThat(close.reason()).isEqualTo("TARGET_DRIFT");
            });
    // 3) 工具 execute() 零调用、零 DISPATCHING、至少一条失败审计。
    assertThat(catalog.calls()).isZero();
    assertThat(store.dispatchingCalls()).isZero();
    assertThat(auditor.snapshot(EDIT_FILE))
        .isNotEmpty()
        .last()
        .satisfies(
            entry -> {
              assertThat(entry.success()).isFalse();
              assertThat(entry.executionMode()).isEqualTo(ToolExecutionMode.DENIED);
              assertThat(entry.errorMessage()).contains("审批目标已变化");
            });
    // 4) 磁盘保留等待期间的修改——拒绝路径零写入。
    assertThat(Files.readString(target, StandardCharsets.UTF_8)).isEqualTo(driftedContent);
  }

  // ---------------------------------------------------------------- 夹具

  private ToolExecutor executor(boolean repromptOnTargetDrift) {
    InteractionPolicy policy =
        new InteractionPolicy(Set.of(EDIT_FILE), Set.of("ADMIN"), repromptOnTargetDrift);
    return new ToolExecutor(
        catalog,
        auditor,
        null,
        null,
        policy,
        new FileTargetVersionResolver(new SensitiveDataSanitizer(List.of()), 8192),
        null,
        store,
        CLOCK);
  }

  private static RunContext interactive(boolean repromptOnTargetDrift) {
    InteractionPolicy policy =
        new InteractionPolicy(Set.of(EDIT_FILE), Set.of("ADMIN"), repromptOnTargetDrift);
    RunContext context =
        new RunContext(
            RUN_ID,
            null,
            SESSION,
            "web_stream",
            RunMode.NORMAL,
            Instant.parse("2026-12-11T00:05:00Z"),
            new CancellationToken(),
            null);
    context.interactiveEnabled(true);
    context.interactionPolicy(policy);
    return context;
  }

  private ToolCallRequest editCall(String oldString, String newString) {
    try {
      JsonNode args =
          MAPPER
              .createObjectNode()
              .put("path", target.toString())
              .put("oldString", oldString)
              .put("newString", newString);
      return new ToolCallRequest("call-edit", EDIT_FILE, MAPPER.writeValueAsString(args));
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }

  /** 走真实挂起路径，拿到交互行构造所需的目标（版本 / 参数指纹与真实解析一致）。 */
  private RunSuspendException suspend(ToolExecutor executor, ToolCallRequest call) {
    try (RunContext.Scope ignored = RunContext.open(interactive(false))) {
      return expectSuspend(() -> executor.executeInteractive(SESSION, call));
    }
  }

  private RunInteraction approvedInteractionFrom(RunSuspendException signal) {
    ResolvedTarget target = signal.resolvedTarget();
    return new RunInteraction(
        "req-1",
        RUN_ID,
        SESSION,
        "trace",
        InteractionType.APPROVAL,
        InteractionStatus.APPROVED,
        "initiator",
        Set.of(),
        Set.of("ADMIN"),
        signal.toolCall().id(),
        EDIT_FILE,
        target.logicalTarget(),
        target.resolvedTarget(),
        target.targetVersion(),
        target.paramsHash(),
        target.paramsSummary(),
        signal.promptPayloadJson(),
        "approver",
        null,
        null,
        CLOCK.instant(),
        ExecutionPhase.PRE_EXEC,
        ExecutionOutcome.NONE,
        null,
        null,
        1L,
        CLOCK.instant().plusSeconds(900),
        CLOCK.instant(),
        CLOCK.instant());
  }

  private static ApprovalPreview approvalPreview(RunSuspendException signal) {
    return ApprovalPreview.fromPayload(signal.promptPayloadJson()).orElse(null);
  }

  private static RunSuspendException expectSuspend(Runnable action) {
    try {
      action.run();
    } catch (RunSuspendException signal) {
      return signal;
    }
    throw new AssertionError("预期抛 RunSuspendException，但调用正常返回");
  }

  private static String hashOf(String content) throws IOException {
    // 用生产口径（FilePaths.sha256 的同一算法）复算：写前哈希必须与解析器算的一致。
    Path temp = Files.createTempFile("drift-hash-", ".txt");
    try {
      Files.writeString(temp, content, StandardCharsets.UTF_8);
      return com.sableos.core.filechange.FilePaths.sha256(temp);
    } finally {
      Files.deleteIfExists(temp);
    }
  }

  /** 记录 execute() 次数的目录：漂移路径必须是 0。 */
  private static final class RecordingCatalog implements ToolCatalog {

    private int calls;

    @Override
    public List<SableTool> toolsFor(com.sableos.core.profile.Profile profile) {
      return List.of();
    }

    @Override
    public SableTool find(String name) {
      if (!EDIT_FILE.equals(name)) {
        return null;
      }
      return new SableTool() {
        @Override
        public String getName() {
          return EDIT_FILE;
        }

        @Override
        public String getDescription() {
          return EDIT_FILE;
        }

        @Override
        public String getInputSchema() {
          return "{}";
        }

        @Override
        public ToolExecutionAttributes executionAttributes() {
          return ToolExecutionAttributes.WRITE_SERIAL;
        }

        @Override
        public ToolResult execute(JsonNode input) {
          calls++;
          return ToolResult.success("edited");
        }
      };
    }

    int calls() {
      return calls;
    }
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
        long durationMs) {}

    @Override
    public void record(ToolInvocationAuditEntry entry) {
      entries.add(entry);
    }

    List<ToolInvocationAuditEntry> snapshot(String toolName) {
      return entries.stream().filter(entry -> toolName.equals(entry.toolName())).toList();
    }
  }

  /** 记录交互行收口与派发次数的内存桩（与 040 的夹具同形，便于对照）。 */
  private static final class RecordingStore implements InteractionStore {

    private final List<Close> closes = new ArrayList<>();
    private int dispatchingCalls;

    record Close(String requestId, ExecutionPhase phase, ExecutionOutcome outcome, String reason) {}

    List<Close> closes() {
      return List.copyOf(closes);
    }

    int dispatchingCalls() {
      return dispatchingCalls;
    }

    @Override
    public void insert(RunInteraction interaction) {}

    @Override
    public Optional<RunInteraction> findById(String requestId) {
      return Optional.empty();
    }

    @Override
    public List<RunInteraction> findByRunIdOrderByCreatedAtAsc(String runId) {
      return List.of();
    }

    @Override
    public Optional<RunInteraction> findPendingByRunId(String runId) {
      return Optional.empty();
    }

    @Override
    public List<RunInteraction> findExpiredPending(Instant now, int limit) {
      return List.of();
    }

    @Override
    public List<RunInteraction> findDispatchingUnknown() {
      return List.of();
    }

    @Override
    public List<RunInteraction> findApprovedPreExecByRunId(String runId) {
      return List.of();
    }

    @Override
    public List<RunInteraction> findExpiredApprovedPreExec(Instant now, int limit) {
      return List.of();
    }

    @Override
    public boolean casTransitionFromPending(
        String requestId,
        long expectedVersion,
        InteractionStatus targetStatus,
        String decidedByPrincipalId,
        String decisionPayloadJson,
        String decisionNote,
        ExecutionPhase initialExecutionPhase,
        String invalidationReason,
        Instant now) {
      return false;
    }

    @Override
    public boolean casMarkDispatching(String requestId, long expectedVersion, Instant now) {
      dispatchingCalls++;
      return true;
    }

    @Override
    public boolean markExecutionConfirmed(
        String requestId, Long toolInvocationId, ExecutionPhase finalPhase, Instant now) {
      return true;
    }

    @Override
    public boolean markExecutionClosed(
        String requestId,
        ExecutionPhase finalPhase,
        ExecutionOutcome finalOutcome,
        String invalidationReason,
        Instant now) {
      closes.add(new Close(requestId, finalPhase, finalOutcome, invalidationReason));
      return true;
    }
  }
}
