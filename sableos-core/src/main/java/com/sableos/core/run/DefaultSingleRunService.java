package com.sableos.core.run;

import com.sableos.core.agent.AgentService;
import com.sableos.core.cost.RunCostEstimator;
import com.sableos.core.cost.RunCostReport;
import com.sableos.core.interaction.SessionBusyException;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.prompt.BudgetExceededException;
import com.sableos.core.provider.Usage;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.security.SessionVisibility;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.core.skill.SkillSelection;
import com.sableos.core.trace.TraceContext;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 018 运行协调器之上的单次非交互执行编排。
 *
 * <p>stage B 校验必须在 {@link SessionManager#open} 与 {@link RunCoordinator#accept}
 * 之前完成：任何前置拒绝都不产生会话、运行或审计行。 受理后的默认会话固定走独立渠道 {@code cli-run}，复用显式 {@code --session} 时绝不新建。
 */
// 规格与 plan 固定类名为 DefaultSingleRunService；PMD 的 Impl 后缀规则对「Default 前缀 + 接口名」属机械误报。
@SuppressWarnings("PMD.ServiceOrDaoClassShouldEndWithImplRule")
public final class DefaultSingleRunService implements SingleRunService {

  private static final Logger LOG = LoggerFactory.getLogger(DefaultSingleRunService.class);
  private static final String OPERATOR_PREFIX = "local:";
  private static final int ERROR_LIMIT = 512;

  /** 035：RUN_TERMINAL 负载里的摘要键（协调器与 CLI 终态增强共用同一字面量）。 */
  private static final String PAYLOAD_SUMMARY = "summary";

  private static final List<String> TOKEN_FIELDS =
      List.of(
          "promptTokens", "completionTokens", "totalTokens", "cacheReadTokens", "cacheWriteTokens");

  private final ProfileRegistry profileRegistry;
  private final SessionManager sessionManager;
  private final AgentService agentService;
  private final RunCoordinator runCoordinator;
  private final RunEventBus runEventBus;
  private final RunAuditReader runAuditReader;
  private final SensitiveDataSanitizer sanitizer;
  private final Clock clock;

  /** 035：终态摘要与 {@code usage} 同源读取，避免两次审计快照不一致。 */
  private final RunSummaryReader runSummaryReader;

  /** 055：费用估算（可空 = 未装配费用能力）；与 usage / summary 共用同一次审计快照。 */
  private final RunCostEstimator costEstimator;

  /** 055：部署级默认开关（{@code sableos.run.cost.enabled}），CLI 未显式指定时使用。 */
  private final boolean costEnabledByDefault;

  /** 051：Skill 绑定解析；null 时点名的 Skill 一律 fail-closed 拒绝（轻量上下文不静默放行）。 */
  private final com.sableos.core.context.ContextLoader contextLoader;

  public DefaultSingleRunService(
      ProfileRegistry profileRegistry,
      SessionManager sessionManager,
      AgentService agentService,
      RunCoordinator runCoordinator,
      RunEventBus runEventBus,
      RunAuditReader runAuditReader,
      SensitiveDataSanitizer sanitizer,
      Clock clock) {
    this(
        profileRegistry,
        sessionManager,
        agentService,
        runCoordinator,
        runEventBus,
        runAuditReader,
        new AuditRunSummaryReader(runAuditReader),
        sanitizer,
        clock,
        null,
        false,
        null);
  }

  /**
   * 035 装配：在既有终态视图里追加运行摘要。
   *
   * @param runSummaryReader 按 runId 汇总五项计数；null 时按 {@code runAuditReader} 现建一个，口径一致
   */
  public DefaultSingleRunService(
      ProfileRegistry profileRegistry,
      SessionManager sessionManager,
      AgentService agentService,
      RunCoordinator runCoordinator,
      RunEventBus runEventBus,
      RunAuditReader runAuditReader,
      RunSummaryReader runSummaryReader,
      SensitiveDataSanitizer sanitizer,
      Clock clock) {
    this(
        profileRegistry,
        sessionManager,
        agentService,
        runCoordinator,
        runEventBus,
        runAuditReader,
        runSummaryReader,
        sanitizer,
        clock,
        null,
        false,
        null);
  }

  /**
   * 055 装配：在 035 结果之上追加费用估算。
   *
   * <p>费用与 {@code usage} / {@code summary} 共用 {@link #outputOf} 里的同一次审计快照，避免并发写入让两个视图 互相矛盾；{@code
   * costEstimator} 为 null 时即使请求开了开关也不产生费用（退化为 055 之前的行为）。
   *
   * @param costEstimator 费用估算器；null = 本部署未装配费用能力
   * @param costEnabledByDefault 请求未显式指定开关时是否估算
   */
  public DefaultSingleRunService(
      ProfileRegistry profileRegistry,
      SessionManager sessionManager,
      AgentService agentService,
      RunCoordinator runCoordinator,
      RunEventBus runEventBus,
      RunAuditReader runAuditReader,
      RunSummaryReader runSummaryReader,
      SensitiveDataSanitizer sanitizer,
      Clock clock,
      RunCostEstimator costEstimator,
      boolean costEnabledByDefault) {
    this(
        profileRegistry,
        sessionManager,
        agentService,
        runCoordinator,
        runEventBus,
        runAuditReader,
        runSummaryReader,
        sanitizer,
        clock,
        costEstimator,
        costEnabledByDefault,
        null);
  }

  /**
   * 051 装配：在 035 结果之上追加 Skill 绑定解析。
   *
   * @param contextLoader 绑定解析器；null 时点名的 Skill 一律按 {@code INVALID_ARGUMENT} 拒绝（fail-closed，
   *     绝不跳过校验直接放行）
   */
  public DefaultSingleRunService(
      ProfileRegistry profileRegistry,
      SessionManager sessionManager,
      AgentService agentService,
      RunCoordinator runCoordinator,
      RunEventBus runEventBus,
      RunAuditReader runAuditReader,
      RunSummaryReader runSummaryReader,
      SensitiveDataSanitizer sanitizer,
      Clock clock,
      com.sableos.core.context.ContextLoader contextLoader) {
    this(
        profileRegistry,
        sessionManager,
        agentService,
        runCoordinator,
        runEventBus,
        runAuditReader,
        runSummaryReader,
        sanitizer,
        clock,
        null,
        false,
        contextLoader);
  }

  /**
   * 051 + 055 完整装配：费用估算与 Skill 绑定解析同时在场。
   *
   * <p>两个字段各自可空、互不依赖：费用缺失只影响 {@code cost}，绑定解析缺失只让点名的 Skill 被拒，其余行为不变。
   */
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：ContextLoader 是无状态的只读协作者（final 类，仅持三个 final Path、一个不可变 List 与一个 int，"
              + "无任何 mutator），构造注入共享同一引用正是依赖注入的意图；本类不返回该字段，也不暴露其内部状态。"
              + "撤销条件：一旦 ContextLoader 变为可变（新增 setter / 非 final 可变字段），须重新评估并移除本抑制。")
  public DefaultSingleRunService(
      ProfileRegistry profileRegistry,
      SessionManager sessionManager,
      AgentService agentService,
      RunCoordinator runCoordinator,
      RunEventBus runEventBus,
      RunAuditReader runAuditReader,
      RunSummaryReader runSummaryReader,
      SensitiveDataSanitizer sanitizer,
      Clock clock,
      RunCostEstimator costEstimator,
      boolean costEnabledByDefault,
      com.sableos.core.context.ContextLoader contextLoader) {
    this.profileRegistry = Objects.requireNonNull(profileRegistry, "profileRegistry 不能为空");
    this.sessionManager = Objects.requireNonNull(sessionManager, "sessionManager 不能为空");
    this.agentService = Objects.requireNonNull(agentService, "agentService 不能为空");
    this.runCoordinator = Objects.requireNonNull(runCoordinator, "runCoordinator 不能为空");
    this.runEventBus = Objects.requireNonNull(runEventBus, "runEventBus 不能为空");
    this.runAuditReader = Objects.requireNonNull(runAuditReader, "runAuditReader 不能为空");
    this.runSummaryReader =
        runSummaryReader == null ? new AuditRunSummaryReader(runAuditReader) : runSummaryReader;
    this.sanitizer = sanitizer == null ? new SensitiveDataSanitizer(List.of()) : sanitizer;
    this.clock = clock == null ? Clock.systemUTC() : clock;
    this.costEstimator = costEstimator;
    this.costEnabledByDefault = costEnabledByDefault;
    this.contextLoader = contextLoader;
  }

  @Override
  public SingleRunOutput execute(
      SingleRunRequest request,
      CancellationToken externalCancellation,
      Consumer<RunEvent> eventListener) {
    Objects.requireNonNull(request, "request 不能为空");
    Instant now = clock.instant();
    SingleRunError stageA = request.stageOneInputError();
    if (stageA != null) {
      return SingleRunOutput.rejected(request.agentName(), stageA, now);
    }
    Profile profile = profileRegistry.get(request.agentName());
    if (profile == null) {
      return rejected(
          request.agentName(),
          SingleRunError.AGENT_NOT_FOUND,
          "Agent not found: " + safeDetail(request.agentName()));
    }
    Session existing = null;
    if (request.sessionId() != null && !request.sessionId().isBlank()) {
      Optional<Session> found = sessionManager.get(request.sessionId());
      if (found.isEmpty()) {
        return rejected(
            request.agentName(),
            SingleRunError.SESSION_NOT_FOUND,
            "Session not found: " + safeDetail(request.sessionId()));
      }
      existing = found.get();
      if (!request.agentName().equals(existing.profileName())) {
        return rejected(
            request.agentName(),
            SingleRunError.SESSION_AGENT_MISMATCH,
            "Session belongs to a different agent: " + safeDetail(request.sessionId()));
      }
    }

    // 051：点名 Skill 的绑定校验必须早于会话创建与运行受理——失败时零会话、零运行、零审计、零模型调用。
    // 放在会话校验之后：会话不存在 / Agent 不匹配是更前置的事实，先报它们才不会把两件事混成「Skill 未绑定」。
    // 语法校验已在 stageOneInputError 完成，这里只做需要读盘的绑定判定。
    SkillSelection.Result skillSelection =
        SkillSelection.checkBindings(contextLoader, request.agentName(), request.skills());
    if (skillSelection.failed()) {
      return rejected(request.agentName(), skillSelection.errorCode(), skillSelection.error());
    }
    List<String> selectedSkills = skillSelection.skills();

    Session session =
        existing != null
            ? existing
            : sessionManager.openOwned(
                TraceContext.CHANNEL_CLI_RUN,
                request.operatorId(),
                request.agentName(),
                SessionManager.OpenIntent.NEW,
                OPERATOR_PREFIX + request.operatorId(),
                SessionVisibility.UNPROTECTED);

    CancellationToken cancellation =
        externalCancellation == null ? new CancellationToken() : externalCancellation;
    try (TraceContext.Scope trace = TraceContext.openRoot(TraceContext.CHANNEL_CLI_RUN)) {
      String runId;
      try {
        runId =
            runCoordinator.accept(
                new RunCoordinator.Request(
                    session.id(),
                    request.agentName(),
                    ENTRY_POINT,
                    RunMode.NORMAL,
                    OPERATOR_PREFIX + request.operatorId(),
                    trace.traceId(),
                    request.timeout(),
                    null));
      } catch (SessionBusyException busy) {
        // 受理前被 WAITING_INPUT 运行占用：属于阶段 B 拒绝（exit 2），不能折叠为执行失败。
        return rejected(request.agentName(), SingleRunError.SESSION_BUSY, busy.getMessage());
      }
      return drive(
          runId, session, request, selectedSkills, cancellation, eventListener, trace.traceId());
    }
  }

  private SingleRunOutput drive(
      String runId,
      Session session,
      SingleRunRequest request,
      List<String> selectedSkills,
      CancellationToken cancellation,
      Consumer<RunEvent> eventListener,
      String traceId) {
    TerminalCapture capture = new TerminalCapture(eventListener);
    AutoCloseable subscription = null;
    AtomicBoolean terminalForwarded = new AtomicBoolean();
    try {
      subscription = runEventBus.subscribe(runId, capture);
      AutoCloseable cancelLink = cancellation.onCancel(() -> runCoordinator.cancel(runId));
      String reply = "";
      try {
        runCoordinator.publishAccepted(runId);
        if (cancellation.isCancelled()) {
          runCoordinator.cancel(runId);
        }
        try (RunContext.Scope ignored = RunContext.open(runCoordinator.context(runId))) {
          // 051：点名只在「本轮」生效——挂到本次运行的 RunContext 上，运行结束随作用域一起失效。
          // 必须在 agentService.process 之前设置（提示在 process 内部组装）。
          markSelectedSkills(selectedSkills);
          reply = agentService.process(session, request.message());
        }
      } catch (RuntimeException failure) {
        RunRecord current = runCoordinator.find(runId).orElse(null);
        if (current == null || !current.status().isTerminal()) {
          runCoordinator.fail(runId, failure);
        }
      } finally {
        closeQuietly(cancelLink);
      }

      RunRecord record = settleTerminal(runId);
      if (record == null) {
        // 受理已发生但终态记录不可见：保留已知标识的 FAILED(1)，并补发唯一 RUN_TERMINAL。
        SingleRunOutput output =
            failed(
                request.agentName(),
                runId,
                session.id(),
                traceId,
                formatted(SingleRunError.EXECUTION_FAILED, "运行记录不可见"));
        forwardTerminal(
            capture, output, eventListener, terminalForwarded, runId, session.id(), traceId);
        return output;
      }
      SingleRunOutput output = outputOf(record, reply, costRequested(request));
      forwardTerminal(capture, record, output, eventListener, terminalForwarded);
      return output;
    } catch (RuntimeException failure) {
      RunRecord record = findQuietly(runId);
      if (record != null && record.status().isTerminal()) {
        SingleRunOutput output = outputOf(record, "", costRequested(request));
        forwardTerminal(capture, record, output, eventListener, terminalForwarded);
        return output;
      }
      return failAfterAccept(
          runId, session, request, failure, capture, eventListener, terminalForwarded, traceId);
    } finally {
      closeQuietly(subscription);
    }
  }

  /** 受理后的未恢复异常：尽量先收敛运行终态，再返回 FAILED(1)；绝不向上抛给 CLI 兜底。 */
  private SingleRunOutput failAfterAccept(
      String runId,
      Session session,
      SingleRunRequest request,
      RuntimeException failure,
      TerminalCapture capture,
      Consumer<RunEvent> eventListener,
      AtomicBoolean terminalForwarded,
      String traceId) {
    RunRecord record = findQuietly(runId);
    if (record == null || !record.status().isTerminal()) {
      try {
        runCoordinator.fail(runId, failure);
      } catch (RuntimeException ignored) {
        // 行缺失等收敛失败不能覆盖已确定的 FAILED/1 退出语义。
      }
    }
    RunRecord settled = null;
    try {
      settled = settleTerminal(runId);
    } catch (RuntimeException ignored) {
      // 终态不可见时退回 FAILED 视图并保留已知标识。
    }
    if (settled != null && settled.status().isTerminal()) {
      SingleRunOutput output = outputOf(settled, "", costRequested(request));
      forwardTerminal(capture, settled, output, eventListener, terminalForwarded);
      return output;
    }
    SingleRunOutput output =
        failed(
            request.agentName(),
            runId,
            session.id(),
            traceId,
            formatted(SingleRunError.EXECUTION_FAILED, failureMessage(failure)));
    forwardTerminal(
        capture, output, eventListener, terminalForwarded, runId, session.id(), traceId);
    return output;
  }

  private SingleRunOutput failed(
      String agent, String runId, String sessionId, String traceId, SingleRunError error) {
    return SingleRunOutput.failed(
        agent, runId, sessionId, traceId, error, 0L, false, clock.instant());
  }

  private static String failureMessage(RuntimeException failure) {
    return failure == null || failure.getMessage() == null ? "执行失败" : failure.getMessage();
  }

  private RunRecord findQuietly(String runId) {
    try {
      return runCoordinator.find(runId).orElse(null);
    } catch (RuntimeException ignored) {
      return null;
    }
  }

  /**
   * 终态收敛：先清掉取消令牌留下的 worker 中断标记，避免 {@code awaitTerminal} 立刻回退到仍是 RUNNING 的旧快照；
   * 随后用令牌/截止时间补迁移，仍未终态时再兜底失败。
   */
  private RunRecord settleTerminal(String runId) {
    boolean interrupted = Thread.interrupted();
    try {
      RunRecord record = runCoordinator.find(runId).orElse(null);
      if (record == null || !record.status().isTerminal()) {
        RunRecord converged = runCoordinator.convergeFromToken(runId);
        if (converged != null) {
          record = converged;
        }
      }
      if (record == null || !record.status().isTerminal()) {
        runCoordinator.fail(runId, new IllegalStateException("运行未进入终态"));
        record = runCoordinator.find(runId).orElse(record);
      }
      return record;
    } finally {
      if (interrupted) {
        Thread.currentThread().interrupt();
      }
    }
  }

  /**
   * 汇总终态视图（055：可选带上费用报告）。
   *
   * <p>费用与 {@code usage} / {@code summary} 共用同一次审计快照：三者若各自查库，并发写入的新行会让「用量为
   * null」与「费用不可计价」对同一次运行给出互相矛盾的结论。
   */
  private SingleRunOutput outputOf(RunRecord record, String reply, boolean costRequested) {
    SingleRunUsage usage = null;
    RunSummary summary = null;
    RunCostReport cost = null;
    try {
      // 一次读快照同时喂给用量、摘要与费用，保证三者看的是同一批审计行。
      RunAuditReader.RunAuditSnapshot snapshot = runAuditReader.readByRunId(record.runId());
      usage = aggregateUsage(snapshot.llmCalls());
      summary = RunSummary.aggregate(snapshot);
      if (costRequested && costEstimator != null) {
        cost = costEstimator.estimate(record.runId(), snapshot.llmCalls());
      }
    } catch (RuntimeException ignored) {
      // 终态与退出码优先；审计不可用时由 usage / summary / cost 保持 null 明示，不伪造零值。
    }
    return toOutput(record, reply, usage, summary, cost);
  }

  /** 本次请求是否要估算费用：显式开关优先，未指定时取部署默认。 */
  private boolean costRequested(SingleRunRequest request) {
    if (request == null || request.cost() == null) {
      return costEnabledByDefault;
    }
    return request.cost().booleanValue();
  }

  /** JSONL 的唯一终态出口：正常与异常收尾共用，保证 enrich 后的 RUN_TERMINAL 恰好一次。 */
  private void forwardTerminal(
      TerminalCapture capture,
      RunRecord record,
      SingleRunOutput output,
      Consumer<RunEvent> eventListener,
      AtomicBoolean forwarded) {
    if (eventListener == null || !forwarded.compareAndSet(false, true)) {
      return;
    }
    RunEvent terminal = capture.terminal();
    if (terminal == null) {
      terminal = runCoordinator.terminalSnapshot(record);
    }
    eventListener.accept(enrich(terminal, output));
  }

  /** 运行记录不可见时的 JSONL 终态出口：有捕获的终态则复用，否则按已知标识合成唯一 RUN_TERMINAL。 */
  private void forwardTerminal(
      TerminalCapture capture,
      SingleRunOutput output,
      Consumer<RunEvent> eventListener,
      AtomicBoolean forwarded,
      String runId,
      String sessionId,
      String traceId) {
    if (eventListener == null || !forwarded.compareAndSet(false, true)) {
      return;
    }
    RunEvent terminal = capture.terminal();
    if (terminal == null) {
      terminal = syntheticTerminal(runId, sessionId, traceId, output);
    }
    eventListener.accept(enrich(terminal, output));
  }

  private RunEvent syntheticTerminal(
      String runId, String sessionId, String traceId, SingleRunOutput output) {
    Instant finished = output.finishedAt() == null ? clock.instant() : output.finishedAt();
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("status", output.status());
    payload.put("terminalReason", output.error() == null ? null : output.error().code());
    payload.put("errorMessage", output.error() == null ? null : output.error().message());
    payload.put("partialOutputIncomplete", output.partialOutputIncomplete());
    payload.put("finishedAt", finished.toString());
    if (output.summary() != null) {
      // 035：合成终态也带摘要（enrich 会覆盖为同一值，这里保证不依赖 enrich 顺序）。
      payload.put(PAYLOAD_SUMMARY, output.summary());
    }
    return new RunEvent(
        RunIds.newEventId(),
        runId,
        sessionId,
        traceId,
        1L,
        RunEventType.RUN_TERMINAL,
        finished,
        payload);
  }

  private SingleRunOutput toOutput(
      RunRecord record,
      String reply,
      SingleRunUsage usage,
      RunSummary summary,
      RunCostReport cost) {
    RunStatus status = record.status();
    SingleRunExitCode exitCode = SingleRunExitCode.fromStatus(status);
    SingleRunError error = errorOf(record);
    String completedReply = status == RunStatus.COMPLETED ? reply : null;
    Instant accepted = record.acceptedAt();
    Instant finished = record.finishedAt() == null ? clock.instant() : record.finishedAt();
    long durationMs =
        accepted == null ? 0L : Math.max(0L, Duration.between(accepted, finished).toMillis());
    return new SingleRunOutput(
        status.name(),
        exitCode.code(),
        record.profileName(),
        record.runId(),
        record.sessionId(),
        record.traceId(),
        completedReply,
        error,
        usage,
        durationMs,
        record.partialOutputIncomplete(),
        finished,
        record.terminalReason(),
        summary,
        cost);
  }

  private SingleRunError errorOf(RunRecord record) {
    RunStatus status = record.status();
    if (status == RunStatus.COMPLETED) {
      return null;
    }
    if (status == RunStatus.TIMED_OUT) {
      return formatted(
          SingleRunError.RUN_TIMED_OUT,
          record.errorMessage() == null ? "运行超过受理时限" : record.errorMessage());
    }
    if (status == RunStatus.CANCELLED) {
      return formatted(
          SingleRunError.RUN_CANCELLED,
          record.errorMessage() == null ? "运行已取消" : record.errorMessage());
    }
    String reason = record.terminalReason();
    String code;
    if (UnattendedInteractionException.REASON_CODE.equals(reason)) {
      code = SingleRunError.UNATTENDED_INTERACTION_UNSUPPORTED;
    } else if (SingleRunError.MODEL_CAPABILITY_VIOLATION.equals(reason)) {
      code = SingleRunError.MODEL_CAPABILITY_VIOLATION;
    } else if (BudgetExceededException.ERROR_CODE.equals(reason)) {
      code = BudgetExceededException.ERROR_CODE;
    } else if (com.sableos.core.context.ContextRuleFileTooLargeException.ERROR_CODE.equals(
        reason)) {
      // 046：规则文件超限是配置类可读失败，沿用稳定错误码（与 Web 400 同一口径）。
      code = com.sableos.core.context.ContextRuleFileTooLargeException.ERROR_CODE;
    } else if (RunCoordinator.REASON_INTERNAL_ERROR.equals(reason)) {
      code = SingleRunError.EXECUTION_FAILED;
    } else {
      code = SingleRunError.PROVIDER_FAILURE;
    }
    return formatted(code, record.errorMessage() == null ? "运行失败" : record.errorMessage());
  }

  private RunEvent enrich(RunEvent terminal, SingleRunOutput output) {
    Map<String, Object> payload = new LinkedHashMap<>(terminal.payload());
    payload.put("reply", output.reply());
    payload.put("usage", output.usage());
    // 035：摘要随唯一 RUN_TERMINAL 一起下发，JSONL 消费方无需再查审计接口。
    // 协调器已带 summary 时保留它（同一 runId 同一口径），避免把已序列化的 Map 再覆盖一层。
    if (!payload.containsKey(PAYLOAD_SUMMARY) && output.summary() != null) {
      payload.put(PAYLOAD_SUMMARY, output.summary());
    }
    payload.put("durationMs", output.durationMs());
    payload.put("exitCode", output.exitCode());
    payload.put("error", output.error());
    return new RunEvent(
        terminal.eventId(),
        terminal.runId(),
        terminal.sessionId(),
        terminal.traceId(),
        terminal.seq(),
        terminal.type(),
        terminal.timestamp(),
        payload);
  }

  /**
   * 三态用量汇总。
   *
   * <p>{@code llmCallCount} 统计全部模型调用（含失败尝试）；token 指标只对成功调用求和。任一成功调用缺少某指标时，该指标整体为 null 并进入 {@code
   * missingFields}，显式零保留为 0。
   *
   * @param calls 归属同一 runId 的模型审计
   * @return 固定字段顺序的三态用量
   */
  static SingleRunUsage aggregateUsage(List<RunAuditReader.LlmCallAuditRecord> calls) {
    List<RunAuditReader.LlmCallAuditRecord> records = calls == null ? List.of() : calls;
    int count = records.size();
    List<Usage> successful = new ArrayList<>();
    for (RunAuditReader.LlmCallAuditRecord call : records) {
      if (call != null && call.success() && call.usage() != null) {
        successful.add(call.usage());
      } else if (call != null && call.success()) {
        successful.add(new Usage(null, null, null, null, null));
      }
    }
    Integer prompt = sum(successful, 0);
    Integer completion = sum(successful, 1);
    Integer total = sum(successful, 2);
    Integer cacheRead = sum(successful, 3);
    Integer cacheWrite = sum(successful, 4);
    List<Integer> values =
        java.util.Arrays.asList(prompt, completion, total, cacheRead, cacheWrite);
    List<String> missing = new ArrayList<>();
    for (int index = 0; index < values.size(); index++) {
      if (values.get(index) == null) {
        missing.add(TOKEN_FIELDS.get(index));
      }
    }
    return new SingleRunUsage(prompt, completion, total, cacheRead, cacheWrite, count, missing);
  }

  private static Integer sum(List<Usage> successful, int metric) {
    if (successful.isEmpty()) {
      return null;
    }
    long sum = 0L;
    for (Usage usage : successful) {
      Integer value = metricValue(usage, metric);
      if (value == null || value < 0) {
        return null;
      }
      sum += value;
      if (sum > Integer.MAX_VALUE) {
        return null;
      }
    }
    return (int) sum;
  }

  private static Integer metricValue(Usage usage, int metric) {
    return switch (metric) {
      case 0 -> usage.promptTokens();
      case 1 -> usage.completionTokens();
      case 2 -> usage.totalTokens();
      case 3 -> usage.cacheReadTokens();
      case 4 -> usage.cacheWriteTokens();
      default -> null;
    };
  }

  /**
   * 051：把点名集合写入本轮运行上下文；运行上下文缺失（无协调器上下文）时静默跳过——此时也不会有人读它。
   *
   * <p>写的是<b>副本</b>（{@code RunContext} 内部再 {@code List.copyOf}），调用方之后修改原列表不会影响本轮提示。
   */
  private static void markSelectedSkills(List<String> selectedSkills) {
    if (selectedSkills == null || selectedSkills.isEmpty()) {
      return;
    }
    RunContext context = RunContext.current();
    if (context != null) {
      context.selectedSkills(selectedSkills);
    }
  }

  private SingleRunOutput rejected(String agent, String code, String message) {
    return SingleRunOutput.rejected(agent, formatted(code, message), clock.instant());
  }

  private SingleRunError formatted(String code, String message) {
    String text = sanitizer.sanitize(message == null ? "" : message).text();
    text = text.replaceAll("[\r\n]", "_");
    if (text.length() > ERROR_LIMIT) {
      text = text.substring(0, ERROR_LIMIT);
    }
    return new SingleRunError(code, text);
  }

  private String safeDetail(String value) {
    return value == null ? "" : sanitizer.sanitizeForLog(value);
  }

  private static void closeQuietly(AutoCloseable closeable) {
    if (closeable == null) {
      return;
    }
    try {
      closeable.close();
    } catch (Exception ignored) {
      // 订阅/回调摘除失败不改变运行终态。
      LOG.debug("运行收尾清理失败（不影响终态）：type={}", ignored.getClass().getSimpleName());
    }
  }

  /** 终态事件先截留，待运行返回并补齐 reply/usage 后由服务转发，确保 JSONL 唯一且最后。 */
  private static final class TerminalCapture implements RunEventSubscriber {

    private final Consumer<RunEvent> downstream;
    private volatile RunEvent terminal;

    private TerminalCapture(Consumer<RunEvent> downstream) {
      this.downstream = downstream;
    }

    private RunEvent terminal() {
      return terminal;
    }

    @Override
    public boolean offer(RunEvent event) {
      if (event != null && event.type() != null && event.type().isTerminal()) {
        terminal = event;
        return true;
      }
      if (downstream != null && event != null) {
        downstream.accept(event);
      }
      return true;
    }

    @Override
    public void closeOnOverflow() {
      // 同步转发不排队，不存在溢出。
    }

    @Override
    public void close() {
      // 无需清理。
    }
  }
}
