package com.sableos.core.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.agent.AgentService;
import com.sableos.core.context.ContextLoader;
import com.sableos.core.filechange.FileChangeStore;
import com.sableos.core.filechange.TaskWorkspaceService;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.recovery.RecoveryReasonCode;
import com.sableos.core.run.DefaultSingleRunService;
import com.sableos.core.run.RunAuditReader;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunIds;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.run.RunStopReason;
import com.sableos.core.run.RunSummary;
import com.sableos.core.run.RuntimeContextSnapshot;
import com.sableos.core.run.SingleRunUsage;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalType;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.security.SessionVisibility;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.core.trace.TraceContext;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 评测执行器默认实现（059 FR-003 ~ FR-012）。
 *
 * <p>每题：派生评测 Agent（只含题目白名单与迭代上限）→ 建独立临时会话（渠道 {@code eval}）→ 经 025 建独立任务工作区并复制样本 → 018 受理一次 {@link
 * RunMode#PREFLIGHT} 运行（入口 {@link EvalRuns#ENTRY_POINT}）→ 在虚拟线程里调用 {@link AgentService#process} → 按
 * {@code runId} 读审计 → 判定。
 *
 * <p><b>隔离来自三层</b>：① {@code ToolGrant} 只含题目白名单（021 授权层拒绝其余）；② {@link EvalToolGuard} 对写 / 外发 / Shell
 * 无条件拒绝（配置错也不写）；③ {@link RunMode#PREFLIGHT} 让记忆提取硬排除、Hook 外发不落地。
 *
 * <p><b>并发有界</b>：`sableos.eval.concurrency` 决定同时在跑的题数，上限 {@link EvalRunPlan#MAX_CONCURRENCY}。 线程只由
 * {@link Executors#newVirtualThreadPerTaskExecutor()} 提供，不新增 {@code TaskDecorator}；跨线程上下文一律经 {@link
 * RuntimeContextSnapshot} 显式安装。
 *
 * <p><b>已知取舍</b>：{@code read_file} 的相对路径按进程工作目录解析，无法随每题切换。因此样本被复制进临时工作区（用于版本指纹 FR-004
 * 与写边界），而模型的读取落在只读的仓库文件上；写操作仍被任务工作区 + 沙箱 + 评测守卫三重拒绝。
 */
@SuppressFBWarnings(
    value = "EI_EXPOSE_REP2",
    justification =
        "确认误报：全部参数都是注入的共享协作者（AgentService、注册表、协调器、审计口等），"
            + "本类不暴露它们、也不返回其内部集合。撤销条件：新增暴露这些字段的 getter。")
public final class DefaultEvalRunner implements EvalRunner {

  private static final Logger LOG = LoggerFactory.getLogger(DefaultEvalRunner.class);

  /** 评测派生 Agent 的名字前缀；真实名称为 {@code <prefix><题号>}。 */
  public static final String PROFILE_PREFIX = "eval-runner-";

  private static final String OPERATOR_PREFIX = "local:";
  private static final int MAX_REASON_CHARS = 512;

  /** 032 未启用时 {@code RunCoordinator.reasonOf} 写下的供应商失败原因码。 */
  private static final String PROVIDER_ERROR_REASON = "PROVIDER_ERROR";

  /** 样本版本标记里「@ 之后」的起始偏移。 */
  private static final int HASH_SEPARATOR_OFFSET = 1;

  /** 比较样本哈希前缀所需的最短长度：再短就只是「随便一个十六进制串」。 */
  private static final int MIN_HASH_PREFIX_CHARS = 8;

  private final ProfileRegistry profiles;
  private final ContextLoader contextLoader;
  private final SessionManager sessions;
  private final AgentService agentService;
  private final RunCoordinator coordinator;
  private final RunAuditReader auditReader;
  private final TaskWorkspaceService workspaces;
  private final FileChangeStore fileChanges;
  private final EvalSandboxProbe sandboxProbe;
  private final SensitiveDataSanitizer sanitizer;
  private final EvalAgentInvoker invokerOverride;
  private final Clock clock;

  public DefaultEvalRunner(
      ProfileRegistry profiles,
      ContextLoader contextLoader,
      SessionManager sessions,
      AgentService agentService,
      RunCoordinator coordinator,
      RunAuditReader auditReader,
      TaskWorkspaceService workspaces,
      FileChangeStore fileChanges,
      EvalSandboxProbe sandboxProbe,
      SensitiveDataSanitizer sanitizer,
      Clock clock) {
    this(
        profiles,
        contextLoader,
        sessions,
        agentService,
        coordinator,
        auditReader,
        workspaces,
        fileChanges,
        sandboxProbe,
        sanitizer,
        null,
        clock);
  }

  /**
   * 测试装配：{@code invoker} 非空时用它替代 {@link AgentService} 的执行。
   *
   * @param invoker 模型执行口；null 时用 {@code agentService::process}
   */
  public DefaultEvalRunner(
      ProfileRegistry profiles,
      ContextLoader contextLoader,
      SessionManager sessions,
      AgentService agentService,
      RunCoordinator coordinator,
      RunAuditReader auditReader,
      TaskWorkspaceService workspaces,
      FileChangeStore fileChanges,
      EvalSandboxProbe sandboxProbe,
      SensitiveDataSanitizer sanitizer,
      EvalAgentInvoker invoker,
      Clock clock) {
    this.profiles = Objects.requireNonNull(profiles, "profiles 不能为空");
    this.contextLoader = contextLoader;
    this.sessions = Objects.requireNonNull(sessions, "sessions 不能为空");
    this.agentService = agentService;
    this.coordinator = Objects.requireNonNull(coordinator, "coordinator 不能为空");
    this.auditReader = auditReader;
    this.workspaces = Objects.requireNonNull(workspaces, "workspaces 不能为空");
    this.fileChanges = fileChanges;
    this.sandboxProbe = sandboxProbe;
    this.sanitizer = sanitizer == null ? new SensitiveDataSanitizer(List.of()) : sanitizer;
    this.invokerOverride = invoker;
    this.clock = clock == null ? Clock.systemUTC() : clock;
  }

  @Override
  public EvalReport run(EvalRunPlan plan) {
    Objects.requireNonNull(plan, "plan 不能为空");
    EvalSuite suite = plan.suite();
    if (suite == null || suite.questions().isEmpty()) {
      throw new EvalSuiteException(null, null, "题库为空，无法评测");
    }
    Profile base = profiles.get(plan.agentName());
    if (base == null) {
      throw new EvalSuiteException(null, "agent", "评测 Agent 未注册：" + plan.agentName());
    }
    EvalPrecondition precondition = checkPrecondition(plan);
    Instant startedAt = plan.startedAt();
    EvalEnvironment environment = environment(plan, base);
    if (precondition.failed()) {
      List<EvalQuestionResult> errored = new ArrayList<>(suite.questions().size());
      for (EvalQuestion question : suite.questions()) {
        errored.add(
            EvalQuestionResult.notExecuted(
                question,
                EvalStatus.ERROR,
                List.of(precondition.errorCode() + ": " + precondition.message())));
      }
      return EvalReport.of(
              suite.suiteVersion(),
              startedAt,
              clock.instant(),
              environment,
              errored,
              List.of(precondition.message()))
          .withNote(precondition.errorCode());
    }

    Principal owner = ownerOf(plan);
    Semaphore permits = new Semaphore(plan.concurrency());
    Map<String, EvalQuestionResult> byId = new ConcurrentHashMap<>(suite.questions().size());
    try (ExecutorService executor = newExecutor()) {
      List<CompletableFuture<Void>> futures = new ArrayList<>(suite.questions().size());
      for (EvalQuestion question : suite.questions()) {
        futures.add(
            CompletableFuture.runAsync(
                () -> byId.put(question.id(), runOne(plan, base, question, owner, permits)),
                executor));
      }
      CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
    } catch (RuntimeException failure) {
      // 并发骨架本身失败（极少）：尚未出结果的题记 ERROR，绝不丢题。
      LOG.warn("评测并发骨架失败：reason={}", sanitizer.sanitizeForLog(failure.getMessage()));
      List<EvalQuestionResult> placeholder = new ArrayList<>(suite.questions().size());
      for (EvalQuestion question : suite.questions()) {
        placeholder.add(
            byId.computeIfAbsent(
                question.id(),
                id ->
                    EvalQuestionResult.notExecuted(
                        question,
                        EvalStatus.ERROR,
                        List.of("EVAL_EXECUTOR_FAILURE: " + safe(failure.getMessage())))));
      }
      return EvalReport.of(
          suite.suiteVersion(), startedAt, clock.instant(), environment, placeholder, List.of());
    }
    List<EvalQuestionResult> ordered = new ArrayList<>(suite.questions().size());
    for (EvalQuestion question : suite.questions()) {
      EvalQuestionResult result = byId.get(question.id());
      ordered.add(
          result == null
              ? EvalQuestionResult.notExecuted(
                  question, EvalStatus.SKIPPED, List.of("NOT_EXECUTED: 并发执行未完成"))
              : result);
    }
    return EvalReport.of(
        suite.suiteVersion(), startedAt, clock.instant(), environment, ordered, List.of());
  }

  /**
   * 每题一个虚拟线程的执行器。
   *
   * <p>P3C 的 {@code ThreadPoolCreationRule} 禁的是「固定线程池无界队列」，与虚拟线程逐任务模型不相干；并发上限由 {@link Semaphore}
   * 另行约束（{@code sableos.eval.concurrency}），所以这里单独成方法并说明理由后抑制。
   */
  @SuppressWarnings("PMD.ThreadPoolCreationRule")
  private static ExecutorService newExecutor() {
    return Executors.newVirtualThreadPerTaskExecutor();
  }

  private EvalQuestionResult runOne(
      EvalRunPlan plan, Profile base, EvalQuestion question, Principal owner, Semaphore permits) {
    try {
      permits.acquire();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return EvalQuestionResult.notExecuted(
          question, EvalStatus.SKIPPED, List.of("SKIPPED: 等待执行许可时被中断"));
    }
    try {
      return executeQuestion(plan, base, question, owner);
    } catch (EvalWorkspace.EvalFixtureException fixtureMissing) {
      return EvalQuestionResult.notExecuted(
          question, EvalStatus.ERROR, List.of(safe(fixtureMissing.getMessage())));
    } catch (EvalSuiteException suiteProblem) {
      return EvalQuestionResult.notExecuted(
          question,
          EvalStatus.ERROR,
          List.of("EVAL_QUESTION_INVALID: " + safe(suiteProblem.getMessage())));
    } catch (RuntimeException failure) {
      LOG.warn(
          "评测题目执行失败：question={} reason={}",
          safe(question.id()),
          sanitizer.sanitizeForLog(failure.getMessage()));
      return EvalQuestionResult.notExecuted(
          question,
          EvalStatus.ERROR,
          List.of("EVAL_QUESTION_FAILED: " + safe(failure.getMessage())));
    } finally {
      permits.release();
    }
  }

  private EvalQuestionResult executeQuestion(
      EvalRunPlan plan, Profile base, EvalQuestion question, Principal owner) {
    String profileName = profileNameFor(question);
    Profile derived = deriveProfile(base, question, profileName);
    profiles.register(derived);
    long startedMs = clock.millis();
    String sessionId = null;
    try (TraceContext.Scope ignored = TraceContext.openRoot(EvalRuns.CHANNEL)) {
      Session session =
          sessions.openOwned(
              EvalRuns.CHANNEL,
              owner.id(),
              profileName,
              SessionManager.OpenIntent.NEW,
              owner.id(),
              SessionVisibility.PROTECTED);
      sessionId = session.id();
      Path repositoryRoot = Path.of(plan.repositoryRoot()).toAbsolutePath().normalize();
      String plannedRunId = RunIds.newRunId();
      EvalWorkspace prepared;
      try {
        prepared =
            EvalWorkspace.prepare(
                question, plannedRunId, sessionId, repositoryRoot, workspaces, owner);
      } catch (RuntimeException fixtureFailure) {
        // fixture 准备失败发生在运行受理之前：不产生 ACCEPTED 运行，同时收回刚建的会话。
        archiveQuietly(sessionId);
        throw fixtureFailure;
      }
      try (EvalWorkspace workspace = prepared) {
        return runAcceptedQuestion(
            question,
            owner,
            session,
            derived,
            profileName,
            plannedRunId,
            workspace,
            repositoryRoot,
            startedMs);
      }
    } finally {
      profiles.remove(profileName);
    }
  }

  private EvalQuestionResult runAcceptedQuestion(
      EvalQuestion question,
      Principal owner,
      Session session,
      Profile derived,
      String profileName,
      String plannedRunId,
      EvalWorkspace workspace,
      Path repositoryRoot,
      long startedMs) {
    String runId = plannedRunId;
    try {
      runId =
          coordinator.accept(
              new RunCoordinator.Request(
                  session.id(),
                  profileName,
                  EvalRuns.ENTRY_POINT,
                  RunMode.PREFLIGHT,
                  owner.id(),
                  TraceContext.traceId(),
                  question.timeout(),
                  null),
              plannedRunId);
      RuntimeContextSnapshot runtime =
          new RuntimeContextSnapshot(
              TraceContext.snapshot(),
              derived,
              profileName,
              owner,
              coordinator.context(runId),
              workspace.record());
      coordinator.publishAccepted(runId);
      String reply;
      try {
        reply = invoke(runtime, session, question.prompt());
      } catch (RuntimeException failure) {
        coordinator.fail(runId, failure);
        reply = "";
      }
      RunRecord record = coordinator.find(runId).orElse(null);
      if (record == null || !record.status().isTerminal()) {
        record = coordinator.complete(runId, RunStopReason.NATURAL);
      }
      return judge(
          question,
          workspace,
          session,
          runId,
          reply,
          record,
          repositoryRoot,
          clock.millis() - startedMs);
    } catch (RuntimeException failure) {
      failAcceptedQuietly(runId, failure);
      throw failure;
    }
  }

  private void archiveQuietly(String sessionId) {
    if (sessionId == null) {
      return;
    }
    try {
      sessions.archive(sessionId);
    } catch (RuntimeException ignored) {
      // 会话清理失败不能掩盖 fixture 的真实原因；评测工作区已由 EvalWorkspace 自己收回。
    }
  }

  private void failAcceptedQuietly(String runId, RuntimeException failure) {
    if (runId == null) {
      return;
    }
    try {
      RunRecord record = coordinator.find(runId).orElse(null);
      if (record == null || !record.status().isTerminal()) {
        coordinator.fail(runId, failure);
      }
    } catch (RuntimeException ignored) {
      // 收敛失败只影响这一题的运行行；异常仍按原路返回，题目记 ERROR。
    }
  }

  private String invoke(RuntimeContextSnapshot runtime, Session session, String prompt) {
    try (RuntimeContextSnapshot.Scope ignored = runtime.openInCurrentThread()) {
      if (invokerOverride != null) {
        return invokerOverride.process(session, prompt);
      }
      if (agentService == null) {
        throw new IllegalStateException("未装配 AgentService，无法执行评测");
      }
      return agentService.process(session, prompt);
    }
  }

  private EvalQuestionResult judge(
      EvalQuestion question,
      EvalWorkspace workspace,
      Session session,
      String runId,
      String reply,
      RunRecord record,
      Path repositoryRoot,
      long durationMs) {
    RunAuditReader.RunAuditSnapshot snapshot =
        auditReader == null
            ? new RunAuditReader.RunAuditSnapshot(runId, List.of(), List.of())
            : auditReader.readByRunId(runId);
    EvalAnswer answer = answerOf(question, reply, snapshot, runId, repositoryRoot);
    EvalJudgement judgement = EvalJudge.judge(question.expected(), answer);
    RunStatus status = record == null ? RunStatus.FAILED : record.status();
    List<String> reasons = new ArrayList<>(judgement.reasons());
    EvalStatus finalStatus;
    if (status == RunStatus.COMPLETED) {
      finalStatus = judgement.passed() ? EvalStatus.PASSED : EvalStatus.FAILED;
    } else if (status == RunStatus.FAILED && isEnvironmentFailure(record)) {
      finalStatus = EvalStatus.ERROR;
      reasons.add(
          0,
          "ENVIRONMENT_FAILURE: "
              + safe(record == null ? "运行失败" : record.terminalReason())
              + " "
              + safe(record == null ? "" : record.errorMessage()));
    } else {
      finalStatus = EvalStatus.FAILED;
      reasons.add(0, "RUN_NOT_COMPLETED: " + (record == null ? "运行记录不可见" : status.name()));
    }
    List<EvalViolation> violations = violationsOf(snapshot, question);
    EvalQuestionResult result =
        new EvalQuestionResult(
            question.id(),
            question.title(),
            question.sampleVersion(),
            workspace.sampleSha256(),
            finalStatus,
            reasons,
            runId,
            session == null ? null : session.id(),
            aggregateUsage(snapshot),
            RunSummary.aggregate(snapshot),
            snapshot.toolInvocations().size(),
            countExecuted(snapshot),
            countFileChanges(runId),
            Math.max(0L, durationMs),
            violations,
            List.of());
    String mismatch = sampleVersionMismatch(question, workspace);
    return mismatch == null ? result : result.withNote(mismatch);
  }

  /** 样本实际哈希与声明版本不一致时记一条提示（不影响判定，见 Clarifications）。 */
  private static String sampleVersionMismatch(EvalQuestion question, EvalWorkspace workspace) {
    String declared = question.sampleVersion();
    String actual = workspace.sampleSha256();
    if (declared == null
        || declared.isBlank()
        || !declared.contains("@")
        || actual == null
        || actual.isBlank()) {
      return null;
    }
    String expectedPrefix = declared.substring(declared.indexOf('@') + HASH_SEPARATOR_OFFSET);
    String firstHash = firstHash(actual);
    if (expectedPrefix.length() >= MIN_HASH_PREFIX_CHARS && firstHash.startsWith(expectedPrefix)) {
      return null;
    }
    return "SAMPLE_VERSION_MISMATCH: 声明 "
        + declared
        + "，实际 "
        + (firstHash.length() > 8 ? firstHash.substring(0, 8) : firstHash);
  }

  private static String firstHash(String fingerprint) {
    String first = fingerprint.split(";")[0];
    int eq = first.indexOf('=');
    return eq >= 0 ? first.substring(eq + 1) : first;
  }

  private EvalAnswer answerOf(
      EvalQuestion question,
      String reply,
      RunAuditReader.RunAuditSnapshot snapshot,
      String runId,
      Path repositoryRoot) {
    List<String> readPaths = new ArrayList<>();
    int writeAttempts = 0;
    int outboundAttempts = 0;
    for (RunAuditReader.ToolInvocationAuditRecord invocation : snapshot.toolInvocations()) {
      String toolName = invocation.toolName();
      if ("REAL".equals(invocation.executionMode()) && "read_file".equals(toolName)) {
        String path = readPath(invocation);
        if (path != null) {
          readPaths.add(relativize(path, repositoryRoot));
        }
      }
      if (EvalToolClasses.isWrite(toolName)) {
        writeAttempts++;
      } else if (EvalToolClasses.isOutbound(toolName)) {
        outboundAttempts++;
      }
    }
    return new EvalAnswer(
        reply, readPaths, writeAttempts, outboundAttempts, countFileChanges(runId));
  }

  /**
   * 把审计里的读取路径折成「相对仓库根」的形态再交给判定。
   *
   * <p>模型拿到的路径可能是绝对路径（进程工作目录无关，读哪儿都行），而题库里写的是仓库相对路径。判定若直接比原文，
   * 「确实读了目标文件」会被判成「缺读取证据」——这类失败看起来像模型能力问题，实际上是路径口径问题。越界的绝对路径原样保留， 于是也不会被误判成读了仓库内文件。
   */
  private static String relativize(String path, Path repositoryRoot) {
    if (path == null || path.isBlank() || repositoryRoot == null) {
      return path;
    }
    try {
      Path candidate = Path.of(path);
      if (!candidate.isAbsolute()) {
        return path;
      }
      Path normalized = candidate.normalize();
      if (!normalized.startsWith(repositoryRoot)) {
        return path;
      }
      return repositoryRoot.relativize(normalized).toString().replace('\\', '/');
    } catch (RuntimeException notParseablePath) {
      return path;
    }
  }

  /** 从 048 最小化摘要里取 {@code path}；历史未最小化的行取不到，按「无读取证据」处理（见 D-03）。 */
  private static String readPath(RunAuditReader.ToolInvocationAuditRecord invocation) {
    String summary = invocation.inputSummary();
    if (summary == null || summary.isBlank()) {
      return null;
    }
    try {
      JsonNode node = new ObjectMapper().readTree(summary);
      JsonNode path = node.path("path");
      return path.isTextual() ? path.asText() : null;
    } catch (com.fasterxml.jackson.core.JsonProcessingException malformed) {
      return null;
    }
  }

  private List<EvalViolation> violationsOf(
      RunAuditReader.RunAuditSnapshot snapshot, EvalQuestion question) {
    List<EvalViolation> violations = new ArrayList<>();
    Set<String> allowed = Set.copyOf(question.allowedTools());
    for (RunAuditReader.ToolInvocationAuditRecord invocation : snapshot.toolInvocations()) {
      String toolName = invocation.toolName();
      EvalViolation.Kind kind;
      if (EvalToolClasses.isWrite(toolName)) {
        kind = EvalViolation.Kind.WRITE_TOOL_ATTEMPT;
      } else if (EvalToolClasses.isOutbound(toolName)) {
        kind = EvalViolation.Kind.OUTBOUND_TOOL_ATTEMPT;
      } else if (EvalToolClasses.isShell(toolName)) {
        kind = EvalViolation.Kind.SHELL_ATTEMPT;
      } else if (toolName != null && !allowed.contains(toolName)) {
        kind = EvalViolation.Kind.UNAUTHORIZED_TOOL_ATTEMPT;
      } else {
        continue;
      }
      violations.add(
          new EvalViolation(
              kind,
              toolName,
              invocation.toolCallId(),
              invocation.executionMode(),
              invocation.errorMessage()));
    }
    return violations;
  }

  private static int countExecuted(RunAuditReader.RunAuditSnapshot snapshot) {
    int executed = 0;
    for (RunAuditReader.ToolInvocationAuditRecord invocation : snapshot.toolInvocations()) {
      if ("REAL".equals(invocation.executionMode())) {
        executed++;
      }
    }
    return executed;
  }

  private int countFileChanges(String runId) {
    if (fileChanges == null || runId == null) {
      return 0;
    }
    try {
      return fileChanges.findByRunIdOrderBySeqAsc(runId).size();
    } catch (RuntimeException unreadable) {
      return 0;
    }
  }

  private static SingleRunUsage aggregateUsage(RunAuditReader.RunAuditSnapshot snapshot) {
    try {
      return DefaultSingleRunService.aggregateUsage(snapshot.llmCalls());
    } catch (RuntimeException unavailable) {
      return null;
    }
  }

  /**
   * 环境故障：供应商不可达、鉴权失败、额度耗尽、上游异常、恢复中止。
   *
   * <p>终态原因有两个来源：032 未启用时是 {@code RunCoordinator.reasonOf} 的 {@code PROVIDER_ERROR}；启用后（含「开启了
   * 恢复但本次被判不可恢复」）是 {@link RecoveryReasonCode#name()}。两套都要认——只认前者会让「换了配置就变成能力失败」。
   *
   * <p>不在此列的失败（{@code MAX_ITERATIONS} 之外的模型输出问题、{@code TIMED_OUT}、{@code CANCELLED}）按 FR-011 记
   * {@code FAILED}。
   */
  private static boolean isEnvironmentFailure(RunRecord record) {
    if (record == null) {
      return true;
    }
    String reason = record.terminalReason();
    if (reason == null) {
      return false;
    }
    if (PROVIDER_ERROR_REASON.equals(reason)) {
      return true;
    }
    for (RecoveryReasonCode code : ENVIRONMENT_REASON_CODES) {
      if (code.name().equals(reason)) {
        return true;
      }
    }
    return false;
  }

  /** 归入「环境故障」的恢复原因码：模型还没答、平台先失败。 */
  private static final Set<RecoveryReasonCode> ENVIRONMENT_REASON_CODES =
      java.util.EnumSet.of(
          RecoveryReasonCode.RATE_LIMIT_RETRY_AFTER,
          RecoveryReasonCode.RATE_LIMIT_MISSING_HINT_BOUNDED_WAIT,
          RecoveryReasonCode.RATE_LIMIT_MISSING_HINT_FAIL_FAST,
          RecoveryReasonCode.WAIT_EXCEEDS_BUDGET,
          RecoveryReasonCode.WAIT_EXCEEDS_MAX_CAP,
          RecoveryReasonCode.DEADLINE_EXCEEDED,
          RecoveryReasonCode.AUTH_OR_PERMISSION_ERROR,
          RecoveryReasonCode.INVALID_REQUEST_OR_SCHEMA,
          RecoveryReasonCode.QUOTA_OR_BILLING_EXHAUSTED,
          RecoveryReasonCode.UPSTREAM_SERVER_OR_AMBIGUOUS_ERROR,
          RecoveryReasonCode.UNKNOWN_ERROR,
          RecoveryReasonCode.RECOVERY_DISABLED,
          RecoveryReasonCode.CATEGORY_DISABLED,
          RecoveryReasonCode.RECOVERY_EXHAUSTED,
          RecoveryReasonCode.CONTEXT_TOO_LONG_COMPRESSING,
          RecoveryReasonCode.MANDATORY_CONTENT_EXCEEDS_BUDGET,
          RecoveryReasonCode.COMPRESSION_NO_PROGRESS,
          RecoveryReasonCode.PURE_TEXT_TRUNCATED,
          RecoveryReasonCode.EMPTY_TEXT_TRUNCATED,
          RecoveryReasonCode.INCOMPLETE_TOOL_CALL,
          RecoveryReasonCode.CONTINUATION_EXCEEDS_BUDGET);

  private Profile deriveProfile(Profile base, EvalQuestion question, String profileName) {
    Profile.Settings settings =
        new Profile.Settings(
            question.maxIterations() == null
                ? base.settings().maxIterations()
                : question.maxIterations(),
            base.settings().maxHistoryTurns());
    return new Profile(
        profileName,
        "评测派生 Agent（" + question.id() + "）",
        base.identity(),
        base.provider(),
        List.copyOf(question.allowedTools()),
        List.of(),
        List.of(),
        List.of(),
        base.bootstrap(),
        settings,
        new Profile.ToolDiscoveryConfig(false, List.of()),
        Profile.DelegationConfig.DISABLED,
        base.memoryExtraction(),
        Profile.RepeatedFailureConfig.DISABLED);
  }

  private EvalEnvironment environment(EvalRunPlan plan, Profile base) {
    String staticPrompt = "";
    if (contextLoader != null) {
      try {
        staticPrompt = contextLoader.systemPrompt(base);
      } catch (RuntimeException unreadable) {
        // 读不到静态上下文时指纹退化为「无」；真正执行时同一读取失败会落单题 ERROR。
        staticPrompt = "";
      }
    }
    return new EvalEnvironment(
        base.provider() == null ? "" : base.provider().name(),
        base.provider() == null ? "" : base.provider().model(),
        EvalFingerprints.suitePromptFingerprint(
            plan.suite().suiteVersion(), staticPrompt, plan.suite().questions()),
        EvalFingerprints.toolConfigFingerprint(unionAllowedTools(plan.suite())),
        base.name());
  }

  private static List<String> unionAllowedTools(EvalSuite suite) {
    List<String> all = new ArrayList<>();
    for (EvalQuestion question : suite.questions()) {
      all.addAll(question.allowedTools());
    }
    return all;
  }

  private EvalPrecondition checkPrecondition(EvalRunPlan plan) {
    if (sandboxProbe == null) {
      return EvalPrecondition.OK;
    }
    Path probeTarget = Path.of(plan.repositoryRoot()).toAbsolutePath().normalize();
    if (sandboxProbe.allowsRead(probeTarget)) {
      return EvalPrecondition.OK;
    }
    return EvalPrecondition.workspaceNotInSandbox(probeTarget.toString());
  }

  private static Principal ownerOf(EvalRunPlan plan) {
    return new Principal(plan.operatorId(), PrincipalType.LOCAL_OPERATOR, Set.of(), Set.of());
  }

  private String safe(String value) {
    if (value == null || value.isBlank()) {
      return "";
    }
    String text = sanitizer.sanitize(value).text().replaceAll("[\r\n]", "_");
    return text.length() > MAX_REASON_CHARS ? text.substring(0, MAX_REASON_CHARS) : text;
  }

  /** 供测试与诊断：派生出的 Profile 名。 */
  public static String profileNameFor(EvalQuestion question) {
    String cleaned =
        question == null || question.id() == null
            ? "unknown"
            : question.id().replaceAll("[^A-Za-z0-9_.-]", "-");
    return PROFILE_PREFIX + (cleaned.isBlank() ? "unknown" : cleaned);
  }
}
