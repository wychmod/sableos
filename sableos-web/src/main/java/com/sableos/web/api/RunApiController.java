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
        null);
  }

  /**
   * 047 完整装配：额外注入上下文取舍诊断的暂存（可空）。
   *
   * <p>轻量装配（单测 standalone）走 14 参兼容构造器即可；此时诊断端点对任何运行都返回 404。开关状态由 {@link
   * com.sableos.core.prompt.ContextDiagnosticsStore#enabled()} 提供，避免 Spring 为原始 {@code boolean}
   * 构造参数找 bean。
   *
   * @param contextDiagnosticsStore 诊断暂存（可空）
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：contextDiagnosticsStore 是注入的只读服务（内部列表由 ReentrantLock 保护），"
              + "本类不返回它，只在端点里读快照。撤销条件：新增暴露该字段的 getter 或 public 字段。")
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
      com.sableos.core.prompt.ContextDiagnosticsStore contextDiagnosticsStore) {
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
