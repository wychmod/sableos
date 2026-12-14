package com.sableos.web.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.agent.AgentService;
import com.sableos.core.interaction.InteractionPolicy;
import com.sableos.core.interaction.InteractionService;
import com.sableos.core.interaction.SessionBusyException;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.run.RunAuditReader;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunEvent;
import com.sableos.core.run.RunEventBus;
import com.sableos.core.run.RunEventSubscriber;
import com.sableos.core.run.RunEventType;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalContext;
import com.sableos.core.security.RunAction;
import com.sableos.core.security.SessionAction;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.core.trace.TraceContext;
import com.sableos.web.api.dto.LlmCallAuditView;
import com.sableos.web.api.dto.RunAuditView;
import com.sableos.web.api.dto.RunCancelView;
import com.sableos.web.api.dto.RunStatusView;
import com.sableos.web.api.dto.RunSummaryView;
import com.sableos.web.api.dto.StartRunRequest;
import com.sableos.web.api.dto.ToolInvocationAuditView;
import com.sableos.web.common.ApiResponse;
import com.sableos.web.error.ResourceNotFoundException;
import com.sableos.web.security.SecurityProperties;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** 流式运行、状态、取消和审计。握手前的错误仍走五字段信封。 */
@RestController
@SuppressFBWarnings(
    value = {"SPRING_ENDPOINT", "EI_EXPOSE_REP2"},
    justification =
        "这些端点在方法内调用 AccessAuthorizer，未认证 401、越权 403。"
            + "注入的 ProfileRegistry 与 ObjectMapper 是协作者，本类不把它们返回给调用方。")
public class RunApiController {

  private final SessionManager sessionManager;
  private final ProfileRegistry profileRegistry;
  private final AgentService agentService;
  private final RunCoordinator coordinator;
  private final RunEventBus bus;
  private final RunAuditReader auditReader;
  private final com.sableos.core.run.RunSummaryReader summaryReader;
  private final AccessAuthorizer authorizer;
  private final InteractionService interactionService;
  private final AsyncTaskExecutor executor;
  private final ObjectMapper objectMapper;
  private final boolean enforced;
  private final InteractionPolicy interactionPolicy;

  /** 047：上下文取舍诊断的暂存（可空：轻量装配没有它时端点恒 404）。 */
  private final com.sableos.core.prompt.ContextDiagnosticsStore contextDiagnosticsStore;

  /** 057：快照读取口（可空：轻量装配没有它时两个只读端点恒 404）。 */
  private final com.sableos.core.checkpoint.RunCheckpointService checkpointService;

  /**
   * 058：恢复前校验端口（可空：轻量装配没有它时核对端点如实报告「未启用核对」）。
   *
   * <p>注入的是 057 的 {@link com.sableos.core.checkpoint.ResumePreflight} 而不是核对器本体：只读端点必须与恢复入口
   * **看同一份结论**，否则界面说「能恢复」、CLI 却拒绝，用户无从判断谁对。
   */
  private final com.sableos.core.checkpoint.ResumePreflight resumePreflight;

  public RunApiController(
      SessionManager sessionManager,
      ProfileRegistry profileRegistry,
      AgentService agentService,
      RunCoordinator coordinator,
      RunEventBus bus,
      RunAuditReader auditReader,
      com.sableos.core.run.RunSummaryReader summaryReader,
      AccessAuthorizer authorizer,
      InteractionService interactionService,
      @Qualifier("agentCallTaskExecutor") AsyncTaskExecutor executor,
      ObjectMapper objectMapper,
      SecurityProperties securityProperties,
      InteractionPolicy interactionPolicy) {
    this(
        sessionManager,
        profileRegistry,
        agentService,
        coordinator,
        bus,
        auditReader,
        summaryReader,
        authorizer,
        interactionService,
        executor,
        objectMapper,
        securityProperties,
        interactionPolicy,
        null,
        null,
        null);
  }

  /**
   * 047 / 057 完整装配：额外注入上下文诊断暂存与快照读取口（均可空）。
   *
   * <p>两者都可空是刻意的：轻量装配（单测 standalone、未开快照部署）不需要它们，端点据 null 返回 404，而不是让整个控制器装配失败。
   *
   * @param contextDiagnosticsStore 上下文诊断暂存（可空）
   * @param checkpointService 运行快照读取口（可空）
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：两个参数都是注入的只读服务（内部集合由锁或不可变快照保护），"
              + "本类不返回它们，只在端点里读。撤销条件：新增暴露相应字段的 getter 或 public 字段。")
  public RunApiController(
      SessionManager sessionManager,
      ProfileRegistry profileRegistry,
      AgentService agentService,
      RunCoordinator coordinator,
      RunEventBus bus,
      RunAuditReader auditReader,
      com.sableos.core.run.RunSummaryReader summaryReader,
      AccessAuthorizer authorizer,
      InteractionService interactionService,
      @Qualifier("agentCallTaskExecutor") AsyncTaskExecutor executor,
      ObjectMapper objectMapper,
      SecurityProperties securityProperties,
      InteractionPolicy interactionPolicy,
      com.sableos.core.prompt.ContextDiagnosticsStore contextDiagnosticsStore,
      com.sableos.core.checkpoint.RunCheckpointService checkpointService) {
    this(
        sessionManager,
        profileRegistry,
        agentService,
        coordinator,
        bus,
        auditReader,
        summaryReader,
        authorizer,
        interactionService,
        executor,
        objectMapper,
        securityProperties,
        interactionPolicy,
        contextDiagnosticsStore,
        checkpointService,
        null);
  }

  /**
   * 058 完整装配：额外注入恢复前校验端口（可空）。
   *
   * @param resumePreflight 恢复前校验端口；null 表示本部署未装配恢复能力（核对端点如实回报 {@code RESUME_UNAVAILABLE}）
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：resumePreflight 是装配根注入的只读协作者（内部只持有只读端口），"
              + "本类不返回它，只在端点里调用校验。撤销条件：新增暴露该字段的 getter。")
  @org.springframework.beans.factory.annotation.Autowired
  public RunApiController(
      SessionManager sessionManager,
      ProfileRegistry profileRegistry,
      AgentService agentService,
      RunCoordinator coordinator,
      RunEventBus bus,
      RunAuditReader auditReader,
      com.sableos.core.run.RunSummaryReader summaryReader,
      AccessAuthorizer authorizer,
      InteractionService interactionService,
      @Qualifier("agentCallTaskExecutor") AsyncTaskExecutor executor,
      ObjectMapper objectMapper,
      SecurityProperties securityProperties,
      InteractionPolicy interactionPolicy,
      com.sableos.core.prompt.ContextDiagnosticsStore contextDiagnosticsStore,
      com.sableos.core.checkpoint.RunCheckpointService checkpointService,
      com.sableos.core.checkpoint.ResumePreflight resumePreflight) {
    this.sessionManager = sessionManager;
    this.profileRegistry = profileRegistry;
    this.agentService = agentService;
    this.coordinator = coordinator;
    this.bus = bus;
    this.auditReader = auditReader;
    this.summaryReader =
        summaryReader == null
            ? new com.sableos.core.run.AuditRunSummaryReader(auditReader)
            : summaryReader;
    this.authorizer = authorizer;
    this.interactionService = interactionService;
    this.executor = executor;
    this.objectMapper = objectMapper;
    this.enforced = securityProperties.enforced();
    this.interactionPolicy =
        interactionPolicy == null ? InteractionPolicy.defaults() : interactionPolicy;
    this.contextDiagnosticsStore = contextDiagnosticsStore;
    this.checkpointService = checkpointService;
    this.resumePreflight = resumePreflight;
  }

  /**
   * 057：读取某次运行的最新快照（只读）。
   *
   * <p>鉴权与 {@code /api/v1/runs/{runId}} 完全同口径：未认证 401、无对象访问权 403、运行不存在 404。运行存在但从未写过快照同样是 404——
   * 「没有快照」就是没有可恢复现场，不编造一条空记录。
   *
   * <p>返回的是脱敏后的投影，不是 {@code payload_json} 原文：待核对项、进度、剩余预算都以只读视图暴露。
   */
  @GetMapping("/api/v1/runs/{runId}/checkpoints/latest")
  public ApiResponse<com.sableos.web.api.dto.RunCheckpointView> latestCheckpoint(
      @PathVariable String runId) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    RunRecord record = requireRun(runId);
    authorizer.requireRunAccess(principal, record, RunAction.READ);
    if (checkpointService == null) {
      throw new ResourceNotFoundException("本次部署未启用运行快照");
    }
    com.sableos.core.checkpoint.RunCheckpoint checkpoint =
        checkpointService
            .latest(record.runId())
            .orElseThrow(() -> new ResourceNotFoundException("运行没有快照: " + runId));
    return ApiResponse.ok(toCheckpointView(record, checkpoint));
  }

  /**
   * 058：读取某次运行的恢复前核对结论（只读）。
   *
   * <p>与 {@code /api/v1/runs/{runId}/checkpoints/latest} 同口径鉴权（未认证 401、无对象访问权 403、运行不存在
   * 404）。这里**只做判定、不执行恢复**： 端点自身不写快照、不写审计、不触发任何工具，重复调用结果稳定。
   *
   * <p>没有快照时按 057 的默认校验结论返回（{@code passed=false} + {@code RESUME_NO_CHECKPOINT}），而不是
   * 404——「运行存在但没有可恢复现场」本身 就是核对要回答的问题，用 200 给出结论比让前端区分 404 的两种含义更清楚。
   */
  @GetMapping("/api/v1/runs/{runId}/resume-verification")
  public ApiResponse<com.sableos.web.api.dto.ResumeVerificationView> resumeVerification(
      @PathVariable String runId) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    RunRecord record = requireRun(runId);
    authorizer.requireRunAccess(principal, record, RunAction.READ);
    com.sableos.core.checkpoint.RunCheckpoint latest =
        checkpointService == null ? null : checkpointService.latest(runId).orElse(null);
    com.sableos.core.checkpoint.ResumeContext context =
        new com.sableos.core.checkpoint.ResumeContext(
            runId,
            record.sessionId(),
            record.profileName(),
            latest,
            com.sableos.core.checkpoint.ResumeState.of(latest),
            latest == null
                ? null
                : com.sableos.core.checkpoint.CheckpointPayloadCodec.decode(latest.payloadJson()),
            checkpointService == null ? List.of() : checkpointService.pendingVerification(runId));
    return ApiResponse.ok(toResumeVerificationView(context));
  }

  private com.sableos.web.api.dto.ResumeVerificationView toResumeVerificationView(
      com.sableos.core.checkpoint.ResumeContext context) {
    com.sableos.core.checkpoint.ResumePreflight.Decision decision = decide(context);
    List<com.sableos.web.api.dto.ResumeVerificationView.CheckView> checks = checksOf(decision);
    if (decision.verdict() instanceof com.sableos.core.checkpoint.verify.ResumeVerdict.Pass pass) {
      return view(
          context,
          true,
          null,
          null,
          null,
          null,
          pass.pendingVerificationCount(),
          checks,
          pass.verifiedCalls().stream().map(action -> action.toolCallId()).toList(),
          List.copyOf(pass.unconfirmedToolCallIds()));
    }
    if (decision.verdict()
        instanceof com.sableos.core.checkpoint.verify.ResumeVerdict.Blocked blocked) {
      return view(
          context,
          false,
          blocked.reasonCode(),
          blocked.explanation(),
          blocked.impactScope(),
          blocked.remediation(),
          blocked.pendingVerificationCount(),
          checks,
          List.of(),
          List.of());
    }
    // 057 的默认校验没有逐项明细：结论照旧，但如实说明「本次没有核对项」。
    return view(
        context,
        decision.passed(),
        decision.reasonCode(),
        decision.detail(),
        decision.passed() ? null : "本次未执行任何工具；原任务进度仍保留在快照里",
        decision.passed() ? null : "按上述原因处理后重新发起恢复",
        decision.pendingVerificationCount(),
        checks,
        List.of(),
        List.of());
  }

  /**
   * 取得校验结论；任何"拿不到结论"的情形都翻译成一条拦下，而不是让端点 500 或误报通过。
   *
   * <p>未装配校验端口、校验抛异常、校验返回 null，三者对调用方的含义相同：**没法确认现场**，因此都按 fail-closed 处理。
   */
  private com.sableos.core.checkpoint.ResumePreflight.Decision decide(
      com.sableos.core.checkpoint.ResumeContext context) {
    com.sableos.core.checkpoint.ResumePreflight preflight = resumePreflight;
    if (preflight == null) {
      return failure(
          com.sableos.core.checkpoint.verify.ResumeReasonCodes.RESUME_UNAVAILABLE,
          "本次部署未启用恢复前核对，无法确认现场",
          "启用带核对能力的部署后再发起恢复，或改用新一轮对话");
    }
    try {
      com.sableos.core.checkpoint.ResumePreflight.Decision decision = preflight.check(context);
      if (decision != null) {
        return decision;
      }
    } catch (RuntimeException failure) {
      // fail-closed：校验崩了不能当作通过，也绝不能把异常抛成 500 让调用方以为「服务坏了」。
      return failure(
          com.sableos.core.checkpoint.verify.ResumeReasonCodes.VERIFIER_ERROR,
          "核对现场时发生异常，已按 fail-closed 暂停恢复",
          "稍后重试；如持续失败，请检查核对依赖的数据是否可读");
    }
    return failure(
        com.sableos.core.checkpoint.verify.ResumeReasonCodes.VERIFIER_ERROR,
        "恢复前校验没有给出结论，已按 fail-closed 暂停恢复",
        "稍后重试；如持续失败，请检查恢复校验的装配");
  }

  /** 一条合成的拦截结论（未装配 / 异常 / 无结论共用）。 */
  private static com.sableos.core.checkpoint.ResumePreflight.Decision failure(
      String reasonCode, String explanation, String remediation) {
    com.sableos.core.checkpoint.verify.ResumeVerdict.Blocked blocked =
        new com.sableos.core.checkpoint.verify.ResumeVerdict.Blocked(
            reasonCode, explanation, "本次未执行任何工具；原任务进度仍保留在快照里", remediation, List.of(), 0);
    return new com.sableos.core.checkpoint.ResumePreflight.Decision(
        false, reasonCode, blocked.composedDetail(), 0, blocked);
  }

  private static List<com.sableos.web.api.dto.ResumeVerificationView.CheckView> checksOf(
      com.sableos.core.checkpoint.ResumePreflight.Decision decision) {
    if (decision.verdict() == null) {
      return List.of();
    }
    return decision.verdict().checks().stream()
        .map(
            check ->
                new com.sableos.web.api.dto.ResumeVerificationView.CheckView(
                    check.name(), check.status().name(), check.detail()))
        .toList();
  }

  private static com.sableos.web.api.dto.ResumeVerificationView view(
      com.sableos.core.checkpoint.ResumeContext context,
      boolean passed,
      String reasonCode,
      String explanation,
      String impactScope,
      String remediation,
      int pendingVerificationCount,
      List<com.sableos.web.api.dto.ResumeVerificationView.CheckView> checks,
      List<String> verifiedToolCalls,
      List<String> unconfirmedToolCalls) {
    return new com.sableos.web.api.dto.ResumeVerificationView(
        context.runId(),
        context.sessionId(),
        context.profileName(),
        context.state().name(),
        passed,
        reasonCode,
        explanation,
        impactScope,
        remediation,
        pendingVerificationCount,
        checks,
        verifiedToolCalls,
        unconfirmedToolCalls);
  }

  /**
   * 057：列出某会话下可恢复的运行（只读），按最新快照时间倒序。
   *
   * <p>包含已收尾的运行（{@code resumable} 为 {@code NOT_RESUMABLE}），由前端决定是否置灰：列表如实反映「这个会话有哪些运行留下了快照」，
   * 而不是替调用方过滤掉「不能恢复」这层信息。
   */
  @GetMapping("/api/v1/sessions/{sessionId}/resumable-runs")
  public ApiResponse<List<com.sableos.web.api.dto.ResumableRunView>> resumableRuns(
      @PathVariable String sessionId) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    Session session =
        sessionManager
            .get(sessionId)
            .orElseThrow(() -> new ResourceNotFoundException("会话不存在: " + sessionId));
    authorizer.requireSessionAccess(principal, session, SessionAction.READ);
    if (checkpointService == null) {
      return ApiResponse.ok(List.of());
    }
    return ApiResponse.ok(
        checkpointService.listResumable(sessionId).stream()
            .map(RunApiController::toResumableView)
            .toList());
  }

  private com.sableos.web.api.dto.RunCheckpointView toCheckpointView(
      RunRecord record, com.sableos.core.checkpoint.RunCheckpoint checkpoint) {
    com.sableos.core.checkpoint.CheckpointPayload payload =
        com.sableos.core.checkpoint.CheckpointPayloadCodec.decode(checkpoint.payloadJson());
    List<com.sableos.web.api.dto.RunCheckpointView.TodoView> todos =
        payload == null
            ? List.of()
            : payload.todos().stream()
                .map(
                    todo ->
                        new com.sableos.web.api.dto.RunCheckpointView.TodoView(
                            todo.content(), todo.status(), todo.activeForm()))
                .toList();
    List<com.sableos.web.api.dto.RunCheckpointView.PendingCallView> pending =
        payload == null
            ? List.of()
            : payload.pendingToolCalls().stream()
                .map(
                    call ->
                        new com.sableos.web.api.dto.RunCheckpointView.PendingCallView(
                            call.toolCallId(), call.toolName(), call.argumentsSummary()))
                .toList();
    List<com.sableos.web.api.dto.RunCheckpointView.ConfirmedResultView> confirmed =
        payload == null
            ? List.of()
            : payload.confirmedResults().stream()
                .map(
                    result ->
                        new com.sableos.web.api.dto.RunCheckpointView.ConfirmedResultView(
                            result.toolCallId(),
                            result.toolName(),
                            result.success(),
                            result.resultSummary()))
                .toList();
    List<com.sableos.web.api.dto.RunCheckpointView.ToolActionView> actions =
        payload == null
            ? List.of()
            : payload.toolActions().stream()
                .map(
                    action ->
                        new com.sableos.web.api.dto.RunCheckpointView.ToolActionView(
                            action.toolCallId(),
                            action.toolName(),
                            action.sideEffect().name(),
                            action.outcome().name()))
                .toList();
    com.sableos.core.checkpoint.CheckpointPayload.ApprovalBindingSummary approval =
        payload == null ? null : payload.approvalBinding();
    return new com.sableos.web.api.dto.RunCheckpointView(
        checkpoint.runId(),
        checkpoint.sessionId(),
        checkpoint.checkpointId(),
        checkpoint.version(),
        checkpoint.kind().name(),
        checkpoint.status().name(),
        checkpoint.terminalPhase() == null ? null : checkpoint.terminalPhase().name(),
        com.sableos.core.checkpoint.ResumeState.of(checkpoint).name(),
        text(checkpoint.createdAt()),
        payload == null || payload.originalTask() == null ? null : payload.originalTask().preview(),
        payload == null ? 0 : payload.messageCount(),
        payload != null && payload.messagesTruncated(),
        todos,
        pending,
        confirmed,
        actions,
        payload == null ? 0L : payload.remainingActiveBudgetMs(),
        com.sableos.core.checkpoint.CheckpointPayloadCodec.pendingVerificationItems(payload),
        payload == null ? null : payload.workspaceId(),
        approval == null
            ? null
            : new com.sableos.web.api.dto.RunCheckpointView.ApprovalBindingView(
                approval.interactionId(),
                approval.logicalTarget(),
                approval.targetVersion(),
                approval.paramsSummary()));
  }

  private static com.sableos.web.api.dto.ResumableRunView toResumableView(
      com.sableos.core.checkpoint.ResumableRun run) {
    return new com.sableos.web.api.dto.ResumableRunView(
        run.runId(),
        run.sessionId(),
        run.profileName(),
        run.latestVersion(),
        run.latestKind().name(),
        run.state().name(),
        run.lastTaskSummary(),
        run.pendingVerificationCount(),
        text(run.createdAt()),
        run.runStatus());
  }

  @PostMapping(
      path = "/api/v1/sessions/{id}/runs/stream",
      produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  public SseEmitter streamSession(
      @PathVariable String id, @RequestBody StartRunRequest request, HttpServletResponse response) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    String content =
        ApiConstraints.requireMessage(request == null ? null : request.content(), "消息");
    Session session =
        sessionManager.get(id).orElseThrow(() -> new ResourceNotFoundException("会话不存在: " + id));
    authorizer.requireSessionAccess(principal, session, SessionAction.RUN);
    return start(session, content, "web_stream", principal, response, request);
  }

  @PostMapping(
      path = "/api/v1/agents/{name}/session/runs/stream",
      produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  public SseEmitter streamAgentSession(
      @PathVariable String name,
      @RequestBody StartRunRequest request,
      HttpServletResponse response) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    if (!profileRegistry.exists(name)) {
      throw new ResourceNotFoundException("Agent 不存在: " + name);
    }
    String content =
        ApiConstraints.requireMessage(request == null ? null : request.content(), "消息");
    // 与 AgentApiController 同口径：enforced 时写共享哨兵属主，local 时保持未保护，避免同一条固定会话
    // 在「流式入口」（硬编码保护）与「旧入口」（跟随模式）之间出现可见性翻转。
    Session session = AdminConsoleSession.open(sessionManager, name, enforced);
    authorizer.requireSessionAccess(principal, session, SessionAction.RUN);
    return start(session, content, "web_admin_stream", principal, response, request);
  }

  @GetMapping(path = "/api/v1/runs/{runId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  public SseEmitter events(@PathVariable String runId, HttpServletResponse response) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    RunRecord record = requireRun(runId);
    authorizer.requireRunAccess(principal, record, RunAction.SUBSCRIBE);
    prepareHeaders(response, record.runId());
    SseEmitter emitter = new SseEmitter(0L);
    if (record.status().isTerminal()) {
      try {
        emitter.send(frame(coordinator.terminalSnapshot(record)));
        emitter.complete();
      } catch (IOException ex) {
        emitter.completeWithError(ex);
      }
      return emitter;
    }
    SsePump pump = new SsePump(emitter, bus.queueCapacity(), objectMapper);
    AutoCloseable subscription = bus.subscribe(runId, pump);
    pump.onClose(subscription);
    executor.submit(pump);
    return emitter;
  }

  @GetMapping("/api/v1/runs/{runId}")
  public ApiResponse<RunStatusView> status(@PathVariable String runId) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    RunRecord record = requireRun(runId);
    authorizer.requireRunAccess(principal, record, RunAction.READ);
    return ApiResponse.ok(toStatus(record));
  }

  /** 022：页面刷新 / 断线重连后查询会话当前是否有等待中的运行。 */
  @GetMapping("/api/v1/sessions/{id}/waiting")
  public ApiResponse<com.sableos.web.api.dto.WaitingRunView> waiting(@PathVariable String id) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    Session session =
        sessionManager.get(id).orElseThrow(() -> new ResourceNotFoundException("会话不存在: " + id));
    authorizer.requireSessionAccess(principal, session, SessionAction.READ);
    return ApiResponse.ok(
        coordinator
            .waitingForSession(id)
            .map(run -> new com.sableos.web.api.dto.WaitingRunView(run.runId(), run.requestId()))
            .orElse(null));
  }

  @GetMapping("/api/v1/runs/{runId}/audit")
  public ApiResponse<RunAuditView> audit(@PathVariable String runId) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    RunRecord record = requireRun(runId);
    authorizer.requireRunAccess(principal, record, RunAction.READ);
    RunAuditReader.RunAuditSnapshot snapshot = auditReader.readByRunId(runId);
    return ApiResponse.ok(
        new RunAuditView(
            record.runId(),
            record.sessionId(),
            record.traceId(),
            snapshot.llmCalls().stream().map(RunApiController::toLlm).toList(),
            snapshot.toolInvocations().stream().map(RunApiController::toTool).toList()));
  }

  /**
   * 047：按需读取某次运行的上下文取舍诊断。
   *
   * <p>鉴权与 {@code /api/v1/runs/{runId}} 同口径（未认证 401、无权 403、运行不存在 404）。诊断在进程内暂存、默认关闭：
   * 开关关闭或该运行没有留下诊断时返回 200 + 空 {@code turns}，不伪造数据。
   */
  @GetMapping("/api/v1/runs/{runId}/context-diagnostics")
  public ApiResponse<com.sableos.web.api.dto.ContextDiagnosticsView> contextDiagnostics(
      @PathVariable String runId) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    RunRecord record = requireRun(runId);
    authorizer.requireRunAccess(principal, record, RunAction.READ);
    if (contextDiagnosticsStore == null) {
      throw new ResourceNotFoundException("本次部署未启用上下文诊断: " + runId);
    }
    return ApiResponse.ok(
        contextDiagnosticsStore
            .find(runId)
            .map(
                snapshot ->
                    com.sableos.web.api.dto.ContextDiagnosticsView.from(
                        snapshot, contextDiagnosticsStore.enabled()))
            .orElseGet(
                () ->
                    new com.sableos.web.api.dto.ContextDiagnosticsView(
                        record.runId(),
                        record.sessionId(),
                        contextDiagnosticsStore.enabled(),
                        List.of())));
  }

  @PostMapping("/api/v1/runs/{runId}/cancel")
  public ApiResponse<RunCancelView> cancel(@PathVariable String runId) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    RunRecord record = requireRun(runId);
    authorizer.requireRunAccess(principal, record, RunAction.CANCEL);
    RunCoordinator.CancelOutcome outcome = coordinator.cancel(runId);
    RunRecord updated = outcome.record();
    if (outcome.cancelAccepted() && interactionService != null) {
      interactionService.onRunCancelled(runId, principal.id());
    }
    return ApiResponse.ok(
        new RunCancelView(
            updated.runId(),
            updated.status().name(),
            outcome.cancelAccepted(),
            outcome.alreadyTerminal(),
            updated.terminalReason(),
            text(updated.finishedAt())));
  }

  private SseEmitter start(
      Session session,
      String content,
      String entryPoint,
      Principal principal,
      HttpServletResponse response,
      StartRunRequest request) {
    boolean interactive = request != null && Boolean.TRUE.equals(request.interactive());
    if (interactive && !enforced) {
      throw new com.sableos.core.security.ForbiddenException("本地模式不支持交互运行");
    }
    var waiting = coordinator.waitingForSession(session.id());
    if (waiting.isPresent()) {
      RunCoordinator.WaitingRun run = waiting.get();
      throw new SessionBusyException(session.id(), run.runId(), run.requestId());
    }
    Duration waitTimeout =
        InteractionWaitTimeouts.resolve(
            interactive, request == null ? null : request.waitTimeoutSeconds(), interactionPolicy);
    String owner = principal.isAuthenticated() ? principal.id() : null;
    String runId =
        coordinator.accept(
            new RunCoordinator.Request(
                session.id(),
                session.profileName(),
                entryPoint,
                RunMode.NORMAL,
                owner,
                TraceContext.traceId(),
                null,
                null,
                interactive,
                waitTimeout,
                interactionPolicy));
    prepareHeaders(response, runId);
    SseEmitter emitter = new SseEmitter(0L);
    SsePump pump = new SsePump(emitter, bus.queueCapacity(), objectMapper);
    AutoCloseable subscription = bus.subscribe(runId, pump);
    pump.onClose(subscription);
    coordinator.publishAccepted(runId);
    executor.submit(pump);
    com.sableos.core.run.RunContext runContext = coordinator.context(runId);
    try (com.sableos.core.run.RunContext.Scope ignored =
        com.sableos.core.run.RunContext.open(runContext)) {
      executor.submit(
          () -> {
            try {
              agentService.process(session, content);
            } catch (RuntimeException ex) {
              // 失败终态由 AgentService 写入。这里吞掉是为了不让执行器再打一条未处理异常。
            }
          });
    }
    return emitter;
  }

  private RunRecord requireRun(String runId) {
    return coordinator.find(runId).orElseThrow(() -> new ResourceNotFoundException("运行不存在"));
  }

  private static void prepareHeaders(HttpServletResponse response, String runId) {
    response.setHeader("X-Run-Id", runId);
    response.setHeader("Cache-Control", "no-cache, no-transform");
    response.setHeader("X-Accel-Buffering", "no");
  }

  private static String text(java.time.Instant instant) {
    return instant == null ? null : instant.toString();
  }

  private org.springframework.web.servlet.mvc.method.annotation.SseEmitter.SseEventBuilder frame(
      RunEvent event) throws IOException {
    return SseEmitter.event()
        .id(Long.toString(event.seq()))
        .name(event.type().name())
        .data(objectMapper.writeValueAsString(event));
  }

  private RunStatusView toStatus(RunRecord record) {
    return new RunStatusView(
        record.runId(),
        record.sessionId(),
        record.parentRunId(),
        record.profileName(),
        record.entryPoint(),
        record.traceId(),
        record.status().name(),
        record.status().isTerminal(),
        record.terminalReason(),
        record.errorMessage(),
        record.partialOutputIncomplete(),
        record.lastSeq(),
        text(record.acceptedAt()),
        text(record.startedAt()),
        text(record.deadlineAt()),
        text(record.finishedAt()),
        record.waitingRequestId(),
        coordinator.activeElapsedMs(record.runId()),
        summaryOf(record.runId()));
  }

  /** 035：运行摘要。审计读取失败不让状态查询整体失败——摘要退化为 {@code null}，状态字段照常返回。 */
  private RunSummaryView summaryOf(String runId) {
    try {
      return RunSummaryView.from(summaryReader.readByRunId(runId));
    } catch (RuntimeException unavailable) {
      return null;
    }
  }

  private static LlmCallAuditView toLlm(RunAuditReader.LlmCallAuditRecord call) {
    Integer prompt = call.usage() == null ? null : call.usage().promptTokens();
    Integer completion = call.usage() == null ? null : call.usage().completionTokens();
    Integer total = call.usage() == null ? null : call.usage().totalTokens();
    return new LlmCallAuditView(
        call.id(),
        call.runId(),
        call.runAssociationAvailable(),
        call.attemptIndex(),
        call.provider(),
        call.model(),
        prompt,
        completion,
        total,
        call.success(),
        call.errorMessage(),
        call.durationMs(),
        text(call.createdAt()));
  }

  private static ToolInvocationAuditView toTool(RunAuditReader.ToolInvocationAuditRecord call) {
    return new ToolInvocationAuditView(
        call.id(),
        call.runId(),
        call.runAssociationAvailable(),
        call.toolCallId(),
        call.executionMode(),
        call.toolName(),
        call.success(),
        call.errorMessage(),
        call.durationMs(),
        text(call.createdAt()),
        call.inputMinimized(),
        call.inputSummary());
  }

  /** 有界队列把事件写进 SSE。断线只关闭自己。 */
  static final class SsePump implements Runnable, RunEventSubscriber {

    private final SseEmitter emitter;
    private final ArrayBlockingQueue<RunEvent> queue;
    private final ObjectMapper objectMapper;
    private volatile boolean closed;
    private AutoCloseable subscription;

    SsePump(SseEmitter emitter, int capacity, ObjectMapper objectMapper) {
      this.emitter = emitter;
      this.queue = new ArrayBlockingQueue<>(Math.max(capacity, 1));
      this.objectMapper = objectMapper;
    }

    void onClose(AutoCloseable subscription) {
      this.subscription = subscription;
      emitter.onCompletion(this::closeQuietly);
      emitter.onTimeout(this::closeQuietly);
      emitter.onError(error -> closeQuietly());
    }

    @Override
    public boolean offer(RunEvent event) {
      if (closed) {
        return false;
      }
      return queue.offer(event);
    }

    @Override
    public void closeOnOverflow() {
      closed = true;
      emitter.complete();
    }

    @Override
    public void close() {
      closed = true;
    }

    @Override
    public void run() {
      while (!closed) {
        try {
          RunEvent event = queue.poll(1, TimeUnit.SECONDS);
          if (event == null) {
            continue;
          }
          emitter.send(
              SseEmitter.event()
                  .id(Long.toString(event.seq()))
                  .name(event.type().name())
                  .data(objectMapper.writeValueAsString(event)));
          if (event.type() == RunEventType.RUN_TERMINAL) {
            emitter.complete();
            closeQuietly();
            return;
          }
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          closeQuietly();
          return;
        } catch (IOException | IllegalStateException ex) {
          closeQuietly();
          return;
        }
      }
    }

    private void closeQuietly() {
      closed = true;
      AutoCloseable current = subscription;
      if (current == null) {
        return;
      }
      try {
        current.close();
      } catch (Exception closeError) {
        closed = true;
      }
    }
  }
}
