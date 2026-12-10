package com.sableos.core.interaction;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.run.RunStore;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.Principal;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 交互请求的默认实现：鉴权、惰性到期、乐观锁决定、恢复调度与启动期对账。 */
@SuppressFBWarnings(
    value = "EI_EXPOSE_REP2",
    justification =
        "确认误报：InteractionStore / RunStore / RunCoordinator 等均为注入的共享协作者，本类不返回它们、也不暴露其内部集合；"
            + "撤销条件：一旦新增暴露上述字段的 getter 或 public 字段，须重新评估。")
public final class DefaultInteractionServiceImpl implements InteractionService {

  private static final Logger LOG = LoggerFactory.getLogger(DefaultInteractionServiceImpl.class);
  private static final int MAX_ANSWER_TEXT = 8192;
  private static final int MAX_NOTE = 2000;

  /** 启动对账单批上限：过期未执行的批准请求不应无限捞，剩下的下一轮（重启或下次扫描）继续。 */
  private static final int RECONCILE_BATCH_LIMIT = 200;

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final InteractionStore interactionStore;
  private final RunStore runStore;
  private final RunCoordinator runCoordinator;
  private final AccessAuthorizer authorizer;
  private final InteractionPolicy policy;
  private final InteractionResumeScheduler resumeScheduler;
  private final ActionReconciliationProbe reconciliationProbe;
  private final Clock clock;

  public DefaultInteractionServiceImpl(
      InteractionStore interactionStore,
      RunStore runStore,
      RunCoordinator runCoordinator,
      AccessAuthorizer authorizer,
      InteractionPolicy policy,
      InteractionResumeScheduler resumeScheduler,
      ActionReconciliationProbe reconciliationProbe,
      Clock clock) {
    this.interactionStore = interactionStore;
    this.runStore = runStore;
    this.runCoordinator = runCoordinator;
    this.authorizer = authorizer;
    this.policy = policy == null ? InteractionPolicy.defaults() : policy;
    this.resumeScheduler = resumeScheduler;
    this.reconciliationProbe = reconciliationProbe;
    this.clock = clock == null ? Clock.systemUTC() : clock;
  }

  @Override
  public List<RunInteraction> listByRunId(String runId, Principal principal) {
    RunRecord run = runStore.findById(runId).orElseThrow(() -> new MissingRunException(runId));
    authorizer.requireRunAccess(principal, run, com.sableos.core.security.RunAction.READ);
    List<RunInteraction> interactions = interactionStore.findByRunIdOrderByCreatedAtAsc(runId);
    Instant now = clock.instant();
    for (RunInteraction interaction : interactions) {
      if (interaction.status() == InteractionStatus.PENDING
          && !now.isBefore(interaction.expiresAt())) {
        expire(interaction);
      }
    }
    return interactionStore.findByRunIdOrderByCreatedAtAsc(runId);
  }

  @Override
  public InteractionRespondResult respond(
      String requestId, InteractionDecision decision, Principal principal) {
    RunInteraction interaction =
        interactionStore
            .findById(requestId)
            .orElseThrow(() -> new InteractionNotFoundException(requestId));
    RunRecord run =
        runStore
            .findById(interaction.runId())
            .orElseThrow(() -> new MissingRunException(interaction.runId()));
    Principal current = authorizer.requireAuthenticated(principal);
    authorizer.requireInteractionRespondAccess(current, run, interaction);
    validate(interaction, decision);
    Instant now = clock.instant();
    if (interaction.status() == InteractionStatus.PENDING
        && !now.isBefore(interaction.expiresAt())) {
      expire(interaction);
      throw new InteractionConflictException(
          requestId, InteractionStatus.EXPIRED, "ALREADY_EXPIRED", "交互请求已到期");
    }
    String payloadJson = decisionJson(decision);
    if (interaction.status() != InteractionStatus.PENDING) {
      return replayOrConflict(interaction, current, decision, payloadJson, run);
    }
    InteractionStatus target = targetStatus(decision.decision());
    ExecutionPhase phase =
        target == InteractionStatus.APPROVED ? ExecutionPhase.PRE_EXEC : ExecutionPhase.NONE;
    boolean won =
        interactionStore.casTransitionFromPending(
            requestId,
            interaction.version(),
            target,
            current.id(),
            payloadJson,
            decision.note(),
            phase,
            null,
            now);
    if (!won) {
      RunInteraction latest =
          interactionStore
              .findById(requestId)
              .orElseThrow(() -> new InteractionNotFoundException(requestId));
      return replayOrConflict(latest, current, decision, payloadJson, run);
    }
    RunInteraction decided =
        interactionStore
            .findById(requestId)
            .orElseThrow(() -> new InteractionNotFoundException(requestId));
    boolean resumed = resumeRun(decided, current);
    return new InteractionRespondResult(decided, false, runStatus(decided.runId()), resumed);
  }

  @Override
  public void onRunCancelled(String runId, String cancelledByPrincipalId) {
    // ① 尚未决策（PENDING）的请求：走唯一合法的离开 PENDING 的 CAS。
    interactionStore
        .findPendingByRunId(runId)
        .ifPresent(
            pending -> {
              boolean closed =
                  interactionStore.casTransitionFromPending(
                      pending.requestId(),
                      pending.version(),
                      InteractionStatus.CANCELLED,
                      cancelledByPrincipalId,
                      null,
                      "运行已取消",
                      ExecutionPhase.NONE,
                      "RUN_CANCELLED",
                      clock.instant());
              if (!closed) {
                LOG.debug("取消联动未赢得 CAS：requestId={}", safe(pending.requestId()));
              }
            });

    // ② 已批准、尚未派发（APPROVED + PRE_EXEC）的请求：022 FR-007 要求「批准先成立后，
    //    取消仍能停止尚未开始的工具」。执行前的取消确实拦住了动作（ToolExecutor 复检），
    //    但此前交互行会永久停在 PRE_EXEC——既没有终态也没有原因，重启对账也捞不到它。
    //    这里把它收成 CANCELLED / NONE / RUN_CANCELLED，让「停住了」和「留痕了」同时成立。
    for (RunInteraction approved : interactionStore.findApprovedPreExecByRunId(runId)) {
      boolean closed =
          interactionStore.markExecutionClosed(
              approved.requestId(),
              ExecutionPhase.NONE,
              ExecutionOutcome.NONE,
              "RUN_CANCELLED",
              clock.instant());
      if (closed) {
        LOG.info("取消联动收口已批准的未执行请求：runId={} requestId={}", safe(runId), safe(approved.requestId()));
      } else {
        // 未赢下条件更新 = 已被别的路径（派发 / 对账 / 并发取消）收口，属正常竞争，不重试。
        LOG.debug("取消联动未收口已批准请求（已被并发收口）：requestId={}", safe(approved.requestId()));
      }
    }
  }

  @Override
  public int sweepExpired(int batchSize) {
    int limit = batchSize <= 0 ? 100 : batchSize;
    List<RunInteraction> expired = interactionStore.findExpiredPending(clock.instant(), limit);
    int count = 0;
    for (RunInteraction interaction : expired) {
      if (expire(interaction)) {
        count++;
      }
    }
    return count;
  }

  @Override
  public void reconcileOnStartup() {
    reconcileExpiredApprovedPreExec();
    for (RunRecord run : runStore.findAllWaiting()) {
      if (run.suspendedStateJson() == null || run.suspendedStateJson().isBlank()) {
        runStore.transitionToTerminal(
            run.runId(),
            RunStatus.FAILED,
            "RESUME_STATE_INVALID",
            "挂起快照缺失",
            false,
            Math.max(1L, run.lastSeq()),
            clock.instant());
        continue;
      }
      interactionStore
          .findPendingByRunId(run.runId())
          .ifPresent(
              pending -> {
                if (!clock.instant().isBefore(pending.expiresAt())) {
                  expire(pending);
                }
              });
    }
    if (reconciliationProbe != null) {
      for (RunInteraction interaction : interactionStore.findDispatchingUnknown()) {
        RunRecord run = runStore.findById(interaction.runId()).orElse(null);
        if (run == null) {
          interactionStore.markExecutionClosed(
              interaction.requestId(),
              ExecutionPhase.RECONCILED_UNKNOWN,
              ExecutionOutcome.UNKNOWN,
              "RUN_MISSING",
              clock.instant());
          continue;
        }
        ActionReconciliationProbe.ReconciliationResult result =
            reconciliationProbe.reconcile(run, interaction);
        Instant now = clock.instant();
        if (result.outcome() == ExecutionOutcome.CONFIRMED) {
          boolean confirmed =
              interactionStore.markExecutionConfirmed(
                  interaction.requestId(),
                  result.toolInvocationId(),
                  ExecutionPhase.RECONCILED,
                  now);
          if (!confirmed) {
            interactionStore.markExecutionClosed(
                interaction.requestId(),
                ExecutionPhase.RECONCILED,
                ExecutionOutcome.CONFIRMED,
                result.evidenceSummary(),
                now);
          }
        } else {
          interactionStore.markExecutionClosed(
              interaction.requestId(),
              ExecutionPhase.RECONCILED_UNKNOWN,
              result.outcome() == null ? ExecutionOutcome.UNKNOWN : result.outcome(),
              result.evidenceSummary(),
              now);
          if (!run.status().isTerminal()) {
            runStore.transitionToTerminal(
                run.runId(),
                RunStatus.FAILED,
                "EXTERNAL_ACTION_OUTCOME_UNKNOWN",
                "已批准动作可能已对外执行但结果未确认，为避免重复投递未自动重放",
                false,
                Math.max(1L, run.lastSeq()),
                now);
          }
        }
      }
    }
  }

  @Override
  public RunInteraction pendingForRun(String runId) {
    return interactionStore.findPendingByRunId(runId).orElse(null);
  }

  @Override
  public RunStatus runStatus(String runId) {
    return runStore.findById(runId).map(RunRecord::status).orElse(null);
  }

  @Override
  public RunInteraction find(String requestId) {
    return interactionStore.findById(requestId).orElse(null);
  }

  private boolean resumeRun(RunInteraction interaction, Principal principal) {
    Map<String, Object> payload = resumedPayload(interaction, principal);
    String suspendedStateJson =
        runStore.findById(interaction.runId()).map(RunRecord::suspendedStateJson).orElse(null);
    boolean resumed =
        runCoordinator.resumeFromWaiting(interaction.runId(), interaction.requestId(), payload);
    if (resumed && resumeScheduler != null) {
      resumeScheduler.schedule(interaction.runId(), interaction.requestId(), suspendedStateJson);
    }
    return resumed;
  }

  private InteractionRespondResult replayOrConflict(
      RunInteraction interaction,
      Principal principal,
      InteractionDecision decision,
      String payloadJson,
      RunRecord run) {
    String existing = interaction.decisionPayloadJson();
    boolean sameDecision =
        existing != null
            && normalization(existing).equals(normalization(payloadJson))
            && interaction.decidedByPrincipalId() != null
            && interaction.decidedByPrincipalId().equals(principal.id());
    if (sameDecision) {
      return new InteractionRespondResult(interaction, true, run.status(), false);
    }
    String code =
        interaction.status() == InteractionStatus.EXPIRED
            ? "ALREADY_EXPIRED"
            : interaction.status() == InteractionStatus.CANCELLED
                ? "ALREADY_CANCELLED"
                : "CONFLICTING_DECISION";
    throw new InteractionConflictException(
        interaction.requestId(), interaction.status(), code, "交互请求已作出不同决定");
  }

  /**
   * 收口「已批准、已过期、却仍停在 PRE_EXEC」的请求。
   *
   * <p>这些行的来源有两个：批准后进程在执行前崩溃；或取消联动在旧版本里没能收口（见 {@link #onRunCancelled}）。它们既不在 {@code findAllWaiting}
   * 的可见范围（运行可能已终态），也不会被 {@code findDispatchingUnknown} 的对账覆盖。
   *
   * <p>判据是 <b>已过期</b>而不是「仍在 PRE_EXEC」：批准动作的有效期就是执行许可的有效期，过期即不得再执行； 未过期的行保留原状，由 {@link
   * #onRunCancelled} 或正常运行路径处理。
   *
   * <p>用带前置条件的条件更新收口（{@code markExecutionClosed} 只改非终态行），因此与并发派发 / 取消竞争时
   * 不会覆盖别人的结论；赢不到就说明已被处理，属正常，不重试也不报错。
   */
  private void reconcileExpiredApprovedPreExec() {
    int limit = Math.max(1, RECONCILE_BATCH_LIMIT);
    List<RunInteraction> candidates =
        interactionStore.findExpiredApprovedPreExec(clock.instant(), limit);
    for (RunInteraction stale : candidates) {
      boolean closed =
          interactionStore.markExecutionClosed(
              stale.requestId(),
              ExecutionPhase.NONE,
              ExecutionOutcome.NONE,
              "APPROVAL_EXPIRED_BEFORE_EXEC",
              clock.instant());
      if (closed) {
        LOG.warn(
            "启动对账收口过期未执行的批准请求：runId={} requestId={}", safe(stale.runId()), safe(stale.requestId()));
      } else {
        LOG.debug("对账未收口（已被并发处理）：requestId={}", safe(stale.requestId()));
      }
    }
  }

  private boolean expire(RunInteraction interaction) {
    boolean won =
        interactionStore.casTransitionFromPending(
            interaction.requestId(),
            interaction.version(),
            InteractionStatus.EXPIRED,
            null,
            null,
            null,
            ExecutionPhase.NONE,
            "EXPIRED",
            clock.instant());
    if (won) {
      runStore.findById(interaction.runId()).ifPresent(runCoordinator::ensureActive);
      runCoordinator.timeout(interaction.runId());
    }
    return won;
  }

  private static void validate(RunInteraction interaction, InteractionDecision decision) {
    if (decision == null) {
      throw new IllegalArgumentException("决定不能为空");
    }
    if (decision.answerText() != null && decision.answerText().length() > MAX_ANSWER_TEXT) {
      throw new IllegalArgumentException("答复内容不能超过 8192 字符");
    }
    if (decision.note() != null && decision.note().length() > MAX_NOTE) {
      throw new IllegalArgumentException("备注不能超过 2000 字符");
    }
    if (interaction.type() == InteractionType.QUESTION) {
      if (decision.decision() != InteractionDecisionType.ANSWER) {
        throw new IllegalArgumentException("问题请求只接受 ANSWER 决定");
      }
      if (blank(decision.selectedOption()) && blank(decision.answerText())) {
        throw new IllegalArgumentException("选项与答复不能同时为空");
      }
      if (!blank(decision.selectedOption())
          && !interactionOptions(interaction).isEmpty()
          && !interactionOptions(interaction).contains(decision.selectedOption())) {
        throw new IllegalArgumentException("所选选项不在候选项内");
      }
    } else {
      if (decision.decision() != InteractionDecisionType.APPROVE
          && decision.decision() != InteractionDecisionType.DENY) {
        throw new IllegalArgumentException("审批请求只接受 APPROVE 或 DENY");
      }
    }
  }

  private static List<String> interactionOptions(RunInteraction interaction) {
    if (interaction.promptPayloadJson() == null) {
      return List.of();
    }
    try {
      com.fasterxml.jackson.databind.JsonNode node =
          MAPPER.readTree(interaction.promptPayloadJson());
      com.fasterxml.jackson.databind.JsonNode options = node.path("options");
      if (!options.isArray()) {
        return List.of();
      }
      List<String> result = new java.util.ArrayList<>();
      options.forEach(item -> result.add(item.asText()));
      return result;
    } catch (JsonProcessingException ignored) {
      return List.of();
    }
  }

  private static InteractionStatus targetStatus(InteractionDecisionType decision) {
    return switch (decision) {
      case ANSWER -> InteractionStatus.ANSWERED;
      case APPROVE -> InteractionStatus.APPROVED;
      case DENY -> InteractionStatus.DENIED;
    };
  }

  private static String decisionJson(InteractionDecision decision) {
    Map<String, Object> value = new LinkedHashMap<>();
    value.put("decision", decision.decision().name());
    value.put("selectedOption", decision.selectedOption());
    value.put("answerText", decision.answerText());
    value.put("note", decision.note());
    try {
      return MAPPER.writeValueAsString(value);
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalArgumentException("决定序列化失败", e);
    }
  }

  private static String normalization(String json) {
    try {
      return MAPPER.writeValueAsString(MAPPER.readTree(json));
    } catch (JsonProcessingException ignored) {
      return json;
    }
  }

  private Map<String, Object> resumedPayload(RunInteraction interaction, Principal principal) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("requestId", interaction.requestId());
    payload.put("interactionType", interaction.type().name());
    payload.put("decisionStatus", interaction.status().name());
    payload.put("decidedByPrincipalId", principal.id());
    payload.put("resumedAt", clock.instant().toString());
    BudgetHint budget = readBudget(interaction.runId());
    long remaining = Math.max(1L, budget.budgetMs() - budget.elapsedMs());
    payload.put("activeElapsedMs", budget.elapsedMs());
    payload.put("remainingActiveBudgetMs", remaining);
    payload.put("segmentDeadlineAt", clock.instant().plusMillis(remaining).toString());
    return payload;
  }

  private BudgetHint readBudget(String runId) {
    long fallback = 60_000L;
    String json = runStore.findById(runId).map(RunRecord::suspendedStateJson).orElse(null);
    if (json == null || json.isBlank()) {
      return new BudgetHint(fallback, 0L);
    }
    try {
      SuspendedRunState state = MAPPER.readValue(json, SuspendedRunState.class);
      long budget = state.activeBudgetMs() > 0L ? state.activeBudgetMs() : fallback;
      long elapsed = Math.max(0L, Math.min(state.activeElapsedMs(), budget));
      return new BudgetHint(budget, elapsed);
    } catch (JsonProcessingException ignored) {
      return new BudgetHint(fallback, 0L);
    }
  }

  private record BudgetHint(long budgetMs, long elapsedMs) {}

  private static boolean blank(String value) {
    return value == null || value.isBlank();
  }

  /**
   * 日志净化：{@code runId} / {@code requestId} 虽是服务端生成，但取消接口的路径参数来自调用方， 入日志前一律去掉换行（findsecbugs 的 {@code
   * CRLF_INJECTION_LOGS} 只认字面量正则写法，勿抽成常量）。
   */
  private static String safe(String value) {
    return value == null ? "" : value.replaceAll("[\r\n]", "_");
  }

  /** 运行不存在。 */
  public static final class MissingRunException extends RuntimeException {
    public MissingRunException(String runId) {
      super("运行不存在: " + runId);
    }
  }
}
