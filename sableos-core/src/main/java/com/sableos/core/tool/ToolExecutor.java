package com.sableos.core.tool;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.agent.ToolExecutionContext;
import com.sableos.core.filechange.ApprovalBinding;
import com.sableos.core.filechange.ApprovalBindingContext;
import com.sableos.core.hook.HookExecutionStatus;
import com.sableos.core.hook.LifecycleHookEngine;
import com.sableos.core.hook.PreToolHookOutcome;
import com.sableos.core.interaction.ApprovalPreview;
import com.sableos.core.interaction.ApprovalResolution;
import com.sableos.core.interaction.ExecutionOutcome;
import com.sableos.core.interaction.ExecutionPhase;
import com.sableos.core.interaction.InteractionPolicy;
import com.sableos.core.interaction.InteractionQuestionPayload;
import com.sableos.core.interaction.InteractionSandboxChecker;
import com.sableos.core.interaction.InteractionStatus;
import com.sableos.core.interaction.InteractionStore;
import com.sableos.core.interaction.InteractionType;
import com.sableos.core.interaction.ResolvedTarget;
import com.sableos.core.interaction.RunInteraction;
import com.sableos.core.interaction.RunSuspendException;
import com.sableos.core.interaction.TargetVersionResolver;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileContext;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.run.CancellationToken;
import com.sableos.core.run.RunCancelledException;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunEvent;
import com.sableos.core.run.RunEventType;
import com.sableos.core.run.RunTimedOutException;
import com.sableos.core.run.SingleRunService;
import com.sableos.core.run.UnattendedInteractionException;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.trace.TraceContext;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 工具执行与审计的唯一收敛处（FR-002 / FR-010）：授权交集 → 按名解析 → 白名单校验位 → 解析入参 → 执行 → 成败两态写审计。
 *
 * <p>执行权唯一在此——Provider 层绝不调用 {@link SableTool#execute}；{@link com.sableos.core.react.ReActLoop}
 * 只调本类。
 *
 * <p><b>021 授权交集</b>：有 {@link ToolAuthorizationService} 且能取到当前 {@link Profile} 时，每次正式执行前实时求值 {@code
 * Profile 声明 ∩ 运行授权 ∩ 可用性}；拒绝时工具 {@code execute()} 零调用，落 {@code execution_mode=DENIED} 审计（带 {@code
 * [DENIED:<reason>]} 原因码）。无授权服务 / 无 Profile 的既有路径 （17/20/24 节单测）保持原行为，授权由装配层在 {@code
 * ReactConfiguration} 注入。
 *
 * <p><b>任何路径都返回 {@link ToolResult}，不向上抛</b>（FR-009「异常不得被吞掉」= 原因必须留痕于结果与审计、不静默丢弃； research
 * D-07）：未注册、未授权、入参非法、工具执行异常一律收敛为失败结果回填，循环据此继续、由轮数上限兜底（FR-008）。
 */
@edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
    value = "EI_EXPOSE_REP2",
    justification = "确认误报：InteractionStore 是注入的共享协作者，本类不返回它、也不暴露其内部集合。")
public final class ToolExecutor {

  private static final String UNKNOWN_TOOL_PREFIX = "未注册的工具：";
  private static final String PARSE_FAILURE_PREFIX = "工具入参解析失败：";
  private static final String EXECUTION_FAILURE_PREFIX = "工具执行异常：";
  private static final String ALREADY_CONFIRMED_PREFIX =
      "[SKIPPED:ALREADY_CONFIRMED] 已有确定结果，恢复时不重放：";
  private static final String ASK_USER_TOOL = "ask_user";
  private static final String FIELD_SELECTED_OPTION = "selectedOption";
  private static final String FIELD_ANSWER_TEXT = "answerText";
  private static final String FIELD_NOTE = "note";

  /** 029：`hook_executions.event_id` 列宽上限。 */
  private static final int MAX_HOOK_EVENT_ID_CHARS = 128;

  /** 线程安全只读实例，全类共用一个（research 附录 A）。 */
  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static final Logger LOG = LoggerFactory.getLogger(ToolExecutor.class);

  private final ToolCatalog toolCatalog;
  private final ToolInvocationAuditor auditor;
  private final SensitiveDataSanitizer sanitizer;
  private final ToolAuthorizationService authorizationService;
  private final InteractionPolicy interactionPolicy;
  private final TargetVersionResolver targetVersionResolver;
  private final InteractionSandboxChecker sandboxChecker;
  private final InteractionStore interactionStore;
  private final Clock clock;
  private final ToolInvocationIdLookup invocationIdLookup;
  private final com.sableos.core.filechange.TaskWorkspaceStore taskWorkspaceStore;
  private final LifecycleHookEngine lifecycleHookEngine;

  /** 030：试跑工具闸口；null 时旧构造行为完全不变。 */
  private final com.sableos.core.preflight.PreflightToolGate preflightGate;

  /** 043：参数级前置守卫；null 时保持既有语义（不做参数收窄）。 */
  private final ToolPreExecutionGuard preExecutionGuard;

  /** 057：运行快照写入口；null 时断点续执行不生效（既有单测与轻量上下文零改动）。 */
  private final com.sableos.core.checkpoint.RunCheckpointService checkpointService;

  public ToolExecutor(ToolCatalog toolCatalog, ToolInvocationAuditor auditor) {
    this(toolCatalog, auditor, new SensitiveDataSanitizer(java.util.List.of()));
  }

  public ToolExecutor(
      ToolCatalog toolCatalog, ToolInvocationAuditor auditor, SensitiveDataSanitizer sanitizer) {
    this(toolCatalog, auditor, sanitizer, null);
  }

  /**
   * 021 生产装配：带授权服务的执行器。授权服务为 null 时退回纯解析行为（既有单测零破坏）。
   *
   * @param toolCatalog 工具目录
   * @param auditor 审计写入
   * @param sanitizer 敏感参数脱敏器
   * @param authorizationService 执行前授权裁决；null 表示不做授权（仅限无 Profile 的轻量上下文）
   */
  public ToolExecutor(
      ToolCatalog toolCatalog,
      ToolInvocationAuditor auditor,
      SensitiveDataSanitizer sanitizer,
      ToolAuthorizationService authorizationService) {
    this(toolCatalog, auditor, sanitizer, authorizationService, null, null, null, null, null, null);
  }

  /**
   * 022 生产装配：在 021 授权之上增加交互挂起、审批目标复核与沙箱预检。
   *
   * @param interactionPolicy 需审批工具与角色策略
   * @param targetVersionResolver 审批目标版本解析器
   * @param sandboxChecker 批准后执行前沙箱预检
   * @param interactionStore 审批执行阶段 CAS
   * @param clock 可控时钟
   */
  public ToolExecutor(
      ToolCatalog toolCatalog,
      ToolInvocationAuditor auditor,
      SensitiveDataSanitizer sanitizer,
      ToolAuthorizationService authorizationService,
      InteractionPolicy interactionPolicy,
      TargetVersionResolver targetVersionResolver,
      InteractionSandboxChecker sandboxChecker,
      InteractionStore interactionStore,
      Clock clock) {
    this(
        toolCatalog,
        auditor,
        sanitizer,
        authorizationService,
        interactionPolicy,
        targetVersionResolver,
        sandboxChecker,
        interactionStore,
        clock,
        null);
  }

  /**
   * 022 生产装配：在批准执行后把 {@code tool_invocations.id} 回写到交互行。
   *
   * @param invocationIdLookup 按 runId / toolCallId 回查审计主键；null 时不回写
   */
  public ToolExecutor(
      ToolCatalog toolCatalog,
      ToolInvocationAuditor auditor,
      SensitiveDataSanitizer sanitizer,
      ToolAuthorizationService authorizationService,
      InteractionPolicy interactionPolicy,
      TargetVersionResolver targetVersionResolver,
      InteractionSandboxChecker sandboxChecker,
      InteractionStore interactionStore,
      Clock clock,
      ToolInvocationIdLookup invocationIdLookup) {
    this(
        toolCatalog,
        auditor,
        sanitizer,
        authorizationService,
        interactionPolicy,
        targetVersionResolver,
        sandboxChecker,
        interactionStore,
        clock,
        invocationIdLookup,
        null);
  }

  /**
   * 025 生产装配：工具执行期按当前运行绑定活动任务工作区（FR-006 的目录隔离靠这一绑定在生产成立）。
   *
   * @param taskWorkspaceStore 任务工作区存储；null 时不绑定（轻量上下文 / 既有单测零破坏）
   */
  public ToolExecutor(
      ToolCatalog toolCatalog,
      ToolInvocationAuditor auditor,
      SensitiveDataSanitizer sanitizer,
      ToolAuthorizationService authorizationService,
      InteractionPolicy interactionPolicy,
      TargetVersionResolver targetVersionResolver,
      InteractionSandboxChecker sandboxChecker,
      InteractionStore interactionStore,
      Clock clock,
      ToolInvocationIdLookup invocationIdLookup,
      com.sableos.core.filechange.TaskWorkspaceStore taskWorkspaceStore) {
    this(
        toolCatalog,
        auditor,
        sanitizer,
        authorizationService,
        interactionPolicy,
        targetVersionResolver,
        sandboxChecker,
        interactionStore,
        clock,
        invocationIdLookup,
        taskWorkspaceStore,
        null);
  }

  /**
   * 029 生产装配：在 025 之上串联 6 步钩子管道（021 授权 → 022 审批 → PRE_TOOL → 执行前复检 → 执行 → POST_TOOL）。
   *
   * @param lifecycleHookEngine 生命周期 Hook 引擎；null 时保持 028 及以前的执行语义完全不变
   */
  public ToolExecutor(
      ToolCatalog toolCatalog,
      ToolInvocationAuditor auditor,
      SensitiveDataSanitizer sanitizer,
      ToolAuthorizationService authorizationService,
      InteractionPolicy interactionPolicy,
      TargetVersionResolver targetVersionResolver,
      InteractionSandboxChecker sandboxChecker,
      InteractionStore interactionStore,
      Clock clock,
      ToolInvocationIdLookup invocationIdLookup,
      com.sableos.core.filechange.TaskWorkspaceStore taskWorkspaceStore,
      LifecycleHookEngine lifecycleHookEngine) {
    this(
        toolCatalog,
        auditor,
        sanitizer,
        authorizationService,
        interactionPolicy,
        targetVersionResolver,
        sandboxChecker,
        interactionStore,
        clock,
        invocationIdLookup,
        taskWorkspaceStore,
        lifecycleHookEngine,
        null);
  }

  /**
   * 030 生产装配：在 029 六步管道之上增加试跑闸口（位于 PRE_TOOL 之后、真实执行之前）。
   *
   * @param preflightGate 试跑裁决；null 时保持既有语义完全不变
   */
  public ToolExecutor(
      ToolCatalog toolCatalog,
      ToolInvocationAuditor auditor,
      SensitiveDataSanitizer sanitizer,
      ToolAuthorizationService authorizationService,
      InteractionPolicy interactionPolicy,
      TargetVersionResolver targetVersionResolver,
      InteractionSandboxChecker sandboxChecker,
      InteractionStore interactionStore,
      Clock clock,
      ToolInvocationIdLookup invocationIdLookup,
      com.sableos.core.filechange.TaskWorkspaceStore taskWorkspaceStore,
      LifecycleHookEngine lifecycleHookEngine,
      com.sableos.core.preflight.PreflightToolGate preflightGate) {
    this(
        toolCatalog,
        auditor,
        sanitizer,
        authorizationService,
        interactionPolicy,
        targetVersionResolver,
        sandboxChecker,
        interactionStore,
        clock,
        invocationIdLookup,
        taskWorkspaceStore,
        lifecycleHookEngine,
        preflightGate,
        null);
  }

  /**
   * 043 生产装配：在 030 的闸口之上增加参数级前置守卫。
   *
   * @param preExecutionGuard 参数级守卫；null 时保持 030 及以前的执行语义完全不变
   */
  public ToolExecutor(
      ToolCatalog toolCatalog,
      ToolInvocationAuditor auditor,
      SensitiveDataSanitizer sanitizer,
      ToolAuthorizationService authorizationService,
      InteractionPolicy interactionPolicy,
      TargetVersionResolver targetVersionResolver,
      InteractionSandboxChecker sandboxChecker,
      InteractionStore interactionStore,
      Clock clock,
      ToolInvocationIdLookup invocationIdLookup,
      com.sableos.core.filechange.TaskWorkspaceStore taskWorkspaceStore,
      LifecycleHookEngine lifecycleHookEngine,
      com.sableos.core.preflight.PreflightToolGate preflightGate,
      ToolPreExecutionGuard preExecutionGuard) {
    this(
        toolCatalog,
        auditor,
        sanitizer,
        authorizationService,
        interactionPolicy,
        targetVersionResolver,
        sandboxChecker,
        interactionStore,
        clock,
        invocationIdLookup,
        taskWorkspaceStore,
        lifecycleHookEngine,
        preflightGate,
        preExecutionGuard,
        null);
  }

  /**
   * 057 生产装配：在 043 的闸口之上接入运行快照（PRE_TOOL / POST_TOOL_RESULT）。
   *
   * @param checkpointService 快照写入口；null 时保持 043 及以前的执行语义完全不变
   */
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：RunCheckpointService 是注入的共享协作者，本类不返回它，也不暴露其内部集合。"
              + "撤销条件：新增暴露该字段的 getter 或 public 字段。")
  public ToolExecutor(
      ToolCatalog toolCatalog,
      ToolInvocationAuditor auditor,
      SensitiveDataSanitizer sanitizer,
      ToolAuthorizationService authorizationService,
      InteractionPolicy interactionPolicy,
      TargetVersionResolver targetVersionResolver,
      InteractionSandboxChecker sandboxChecker,
      InteractionStore interactionStore,
      Clock clock,
      ToolInvocationIdLookup invocationIdLookup,
      com.sableos.core.filechange.TaskWorkspaceStore taskWorkspaceStore,
      LifecycleHookEngine lifecycleHookEngine,
      com.sableos.core.preflight.PreflightToolGate preflightGate,
      ToolPreExecutionGuard preExecutionGuard,
      com.sableos.core.checkpoint.RunCheckpointService checkpointService) {
    this.toolCatalog = toolCatalog;
    this.auditor = auditor;
    this.sanitizer =
        sanitizer == null ? new SensitiveDataSanitizer(java.util.List.of()) : sanitizer;
    this.authorizationService = authorizationService;
    this.interactionPolicy =
        interactionPolicy == null ? InteractionPolicy.defaults() : interactionPolicy;
    this.targetVersionResolver = targetVersionResolver;
    this.sandboxChecker = sandboxChecker;
    this.interactionStore = interactionStore;
    this.clock = clock == null ? Clock.systemUTC() : clock;
    this.invocationIdLookup = invocationIdLookup;
    this.taskWorkspaceStore = taskWorkspaceStore;
    this.lifecycleHookEngine = lifecycleHookEngine;
    this.preflightGate = preflightGate;
    this.preExecutionGuard = preExecutionGuard;
    this.checkpointService = checkpointService;
  }

  /**
   * 035 US3：本工具是否只读（重复失败提前收尾只对只读工具生效）。
   *
   * <p>放在本类是因为 {@link ToolCatalog} 只由执行器持有：调用方（{@code ReActLoop}）不应为了读一个属性再引一份目录，
   * 否则「工具是否只读」会出现第二个判定来源。
   *
   * @param toolName 工具名
   * @return 已注册且 {@link ToolExecutionAttributes#readOnly()} 为真才返回 true；未注册 / 属性缺席一律 false（保守）
   */
  public boolean isReadOnlyTool(String toolName) {
    if (toolName == null) {
      return false;
    }
    SableTool tool = toolCatalog.find(toolName);
    if (tool == null) {
      return false;
    }
    ToolExecutionAttributes attributes = tool.executionAttributes();
    return attributes != null && attributes.readOnly();
  }

  /**
   * 执行一次模型要求的工具调用。
   *
   * @param sessionId 会话标识（审计落 {@code tool_invocations.session_id}）
   * @param call 模型给出的工具调用请求
   * @return 成功/失败两态结果（失败带原因）；任何路径都不抛异常
   */
  public ToolResult execute(String sessionId, ToolCallRequest call) {
    return execute(sessionId, call, null);
  }

  /**
   * 执行一次模型要求的工具调用，并以 {@code grantOverride} 作为本次调用的授权上限。
   *
   * @param sessionId 会话标识（审计落 {@code tool_invocations.session_id}）
   * @param call 模型给出的工具调用请求
   * @param grantOverride 本次派发声明的授权；null 时按 RunContext / Profile 派生。只缩不扩，不会放宽既有授权。
   * @return 成功/失败两态结果（失败带原因）；任何路径都不抛异常
   */
  public ToolResult execute(String sessionId, ToolCallRequest call, ToolGrant grantOverride) {
    return executePipeline(sessionId, call, grantOverride, true);
  }

  /**
   * 6 步管道的唯一实现。
   *
   * <p>{@code runPreHooks=false} 仅用于 022 已批准路径：PRE_TOOL 与执行前复检已由 {@code executeApproved}
   * 提前完成，避免重复执行。
   */
  private ToolResult executePipeline(
      String sessionId, ToolCallRequest call, ToolGrant grantOverride, boolean runPreHooks) {
    long start = System.currentTimeMillis();
    String toolCallId = call.id() == null || call.id().isBlank() ? fallbackId(call) : call.id();
    SensitiveDataSanitizer.ToolArgumentSummary arguments =
        sanitizer.summarizeArguments(call.name(), call.argumentsJson());
    emitStarted(toolCallId, call.name(), arguments);

    SableTool tool = toolCatalog.find(call.name());
    ToolResult refused = authorizeOrReject(sessionId, call, toolCallId, tool, grantOverride, start);
    if (refused != null) {
      return refused;
    }

    // 对外动作白名单校验在工具入口完成（20 节接线、24 节 WhitelistSandbox 实现）：
    // 文件 / Shell / HTTP / 通知各自在执行前调用 Sandbox.enforce，本层只负责把失败收敛为审计结果

    JsonNode input;
    try {
      input = parseArguments(call.argumentsJson());
    } catch (JsonProcessingException e) {
      // 035：入参解析失败同样未进入 execute()，落 NOT_EXECUTED（仍是失败审计与可重试原因）。
      ToolResult result = ToolResult.failure(PARSE_FAILURE_PREFIX + e.getOriginalMessage(), true);
      return finishWithoutExecution(
          sessionId, call, toolCallId, result, start, ToolExecutionMode.NOT_EXECUTED);
    }

    if (runPreHooks && unattended(RunContext.current())) {
      failUnattendedIfNeeded(sessionId, call, toolCallId, start);
    }

    // PRE_TOOL 与执行前复检（029 / 021）：拒绝时一律零执行。
    if (lifecycleHookEngine != null && runPreHooks) {
      String hookDenial = evaluatePreToolGate(sessionId, call, toolCallId, tool, grantOverride);
      if (hookDenial != null) {
        return finishWithoutExecution(
            sessionId,
            call,
            toolCallId,
            ToolResult.failure(hookDenial, false),
            start,
            ToolExecutionMode.DENIED);
      }
    }

    // 030：试跑闸口位于 021 授权 / 022 审批 / PRE_TOOL 之后、真实执行之前。
    // 只有 REAL 才走到 tool.execute；模拟与跳过只回填结果并按对应执行方式落审计，零真实副作用。
    if (preflightGate != null) {
      Optional<com.sableos.core.preflight.PreflightToolGate.Result> gated =
          preflightGate.evaluate(sessionId, toolCallId, call.name(), call.argumentsJson(), tool);
      if (gated.isPresent()) {
        com.sableos.core.preflight.PreflightToolGate.Result outcome = gated.get();
        if (!outcome.executeTool()) {
          return finishWithoutExecution(
              sessionId, call, toolCallId, outcome.result(), start, outcome.auditMode());
        }
      }
    }

    // 043：参数级前置守卫。放在所有闸口之后、tool.execute() 之前——拒绝时工具零执行、进程零启动，
    // 审计落 DENIED 而不是 REAL（若把判定塞进工具内部，execute 已经进入，口径就变成 REAL 了）。
    String guardDenial = evaluatePreExecutionGuard(call);
    if (guardDenial != null) {
      return finishWithoutExecution(
          sessionId,
          call,
          toolCallId,
          ToolResult.failure(guardDenial, false),
          start,
          ToolExecutionMode.DENIED);
    }

    // 057：恢复重放拦截 + PRE_TOOL 快照（两者同属「异步入账」，见 #prepareCheckpointDispatch）。
    ToolResult replayed = replayGuardResult(sessionId, call, toolCallId, start);
    if (replayed != null) {
      return replayed;
    }
    try {
      // 044 + 045：toolCallId 供「读取版本按调用绑定」与「TOOL_OUTPUT 关联」共用，toolName 供 045 发布口标识来源。
      ToolResult result = withAgentContext(toolCallId, call.name(), () -> tool.execute(input));
      return finishExecuted(sessionId, call, toolCallId, tool, result, start);
    } catch (RuntimeException e) {
      ToolResult result = ToolResult.failure(EXECUTION_FAILURE_PREFIX + e.getMessage(), true);
      return finishExecuted(sessionId, call, toolCallId, tool, result, start);
    }
  }

  /**
   * 入管道前的两道拒绝：工具授权与「工具不存在」。
   *
   * <p>两者的共同点是「{@code execute()} 一次都没进」，因此审计必须落 DENIED / NOT_EXECUTED 而不是 REAL——否则按 REAL 统计的
   * 「实际执行次数」会多算，恢复时的「可能已生效」判断也会被带偏。
   *
   * @return 被拒绝时的结果；放行返回 {@code null}
   */
  private ToolResult authorizeOrReject(
      String sessionId,
      ToolCallRequest call,
      String toolCallId,
      SableTool tool,
      ToolGrant grantOverride,
      long start) {
    ToolAuthorizationDecision decision = authorize(call.name(), grantOverride);
    if (!decision.allowed()) {
      // 授权拒绝：工具 execute() 零调用，审计 execution_mode=DENIED（FR-001 / FR-002）。
      return finishWithoutExecution(
          sessionId,
          call,
          toolCallId,
          ToolResult.failure(decision.message(), false),
          start,
          ToolExecutionMode.DENIED);
    }
    if (tool == null) {
      // 035：「工具不存在」没有进入 execute()，必须落 NOT_EXECUTED，否则按 REAL 统计实际执行次数会多算。
      return finishWithoutExecution(
          sessionId,
          call,
          toolCallId,
          ToolResult.failure(UNKNOWN_TOOL_PREFIX + call.name(), false),
          start,
          ToolExecutionMode.NOT_EXECUTED);
    }
    return null;
  }

  /**
   * 029 / 021：PRE_TOOL Hook 与紧随其后的授权复检、取消检查。
   *
   * <p>三步顺序固定：钩子必须先于复检（放行不得扩大审批范围），取消检查必须在真正派发之前。任一步拒绝即返回原因。
   *
   * @return 拒绝原因（非 null 即拒绝）；全部放行返回 {@code null}
   */
  private String evaluatePreToolGate(
      String sessionId,
      ToolCallRequest call,
      String toolCallId,
      SableTool tool,
      ToolGrant grantOverride) {
    PreToolHookOutcome outcome = evaluatePreTool(sessionId, call, toolCallId, tool);
    if (!outcome.allowed()) {
      return "[DENIED:HOOK_PRE_TOOL] " + outcome.denialReason();
    }
    ToolAuthorizationDecision recheck = authorize(call.name(), grantOverride);
    if (!recheck.allowed()) {
      return recheck.message();
    }
    return cancellationMessage();
  }

  /**
   * 043：参数级守卫的裁决。
   *
   * @return 拒绝原因（非 null 即拒绝，直接落失败结果与审计）；放行或无守卫返回 {@code null}
   */
  private String evaluatePreExecutionGuard(ToolCallRequest call) {
    if (preExecutionGuard == null) {
      return null;
    }
    ToolPreExecutionGuard.Decision decision;
    try {
      decision = preExecutionGuard.check(call.name(), call.argumentsJson());
    } catch (RuntimeException failure) {
      // 守卫自身异常按 fail-closed 拒绝：参数无法判定时不能默认放行。
      // 049：必须留一行日志，否则「某个工具每次都被 GUARD_ERROR 拒掉」在线上完全不可见；
      // 只记异常类型与净化后的 message，不带任何参数原文（argv 是最常见的凭据载体）。
      LOG.warn(
          "参数前置守卫异常，已按 fail-closed 拒绝：tool={} errorType={} reason={}",
          safe(call.name()),
          failure.getClass().getSimpleName(),
          safe(failure.getMessage()));
      return "[DENIED:GUARD_ERROR] 参数策略判定失败，已按 fail-closed 阻断";
    }
    if (decision == null || decision.allowed()) {
      return null;
    }
    return (decision.reason() == null) ? "[DENIED:ARGUMENT_POLICY] 参数策略拒绝" : decision.reason();
  }

  /** 未进入实际执行的路径：只写审计与结束事件，绝不触发 POST_TOOL。 */
  private ToolResult finishWithoutExecution(
      String sessionId,
      ToolCallRequest call,
      String toolCallId,
      ToolResult result,
      long start,
      ToolExecutionMode mode) {
    audit(sessionId, call, toolCallId, result, call.argumentsJson(), start, mode);
    emitFinished(toolCallId, call.name(), result, start);
    logOutcome(call.name(), result, start);
    return result;
  }

  /** 实际执行路径：审计、发布 TOOL_FINISHED，再以同一 eventId 分发 POST_TOOL（结果恒为原值）。 */
  private ToolResult finishExecuted(
      String sessionId,
      ToolCallRequest call,
      String toolCallId,
      SableTool tool,
      ToolResult result,
      long start) {
    audit(sessionId, call, toolCallId, result, call.argumentsJson(), start, ToolExecutionMode.REAL);
    // 057 FR-001：工具结果落地后写 POST_TOOL_RESULT（此后该调用在恢复时不再重放）。
    recordPostToolResult(call, toolCallId, tool, result);
    long durationMs = System.currentTimeMillis() - start;
    RunEvent finished = emitFinished(toolCallId, call.name(), result, start);
    dispatchPostTool(sessionId, call, toolCallId, tool, result, durationMs, finished);
    logOutcome(call.name(), result, start);
    return result;
  }

  /**
   * 057 FR-008：恢复后若模型再次请求「已有确定结果」的同一调用，绝不重跑。
   *
   * <p>顺带完成 PRE_TOOL 快照（FR-001）：只有真正要进入 {@code execute()} 的调用才登记，被拦下 / 被拒绝的调用一次都不写，否则恢复时会把
   * 「从未派发」误读成「可能已经生效」。
   *
   * @return 被拦下时返回拦截结果；放行时返回 {@code null}
   */
  private ToolResult replayGuardResult(
      String sessionId, ToolCallRequest call, String toolCallId, long start) {
    if (isAlreadyConfirmed(call, toolCallId)) {
      return finishWithoutExecution(
          sessionId,
          call,
          toolCallId,
          ToolResult.failure(ALREADY_CONFIRMED_PREFIX + call.name(), false),
          start,
          ToolExecutionMode.NOT_EXECUTED);
    }
    recordPreTool(call, toolCallId, toolCatalog.find(call.name()));
    return null;
  }

  /**
   * 057：该调用是否已有确定结果（恢复后的重放拦截）。
   *
   * <p>只对**有当前运行上下文**的调用判定：没有 {@code RunContext} 的轻量调用（单测 / 直接执行）永远返回 false，既有语义不变。
   */
  private boolean isAlreadyConfirmed(ToolCallRequest call, String toolCallId) {
    if (checkpointService == null) {
      return false;
    }
    RunContext context = RunContext.current();
    if (context == null || context.runId() == null) {
      return false;
    }
    try {
      return checkpointService.isConfirmed(context.runId(), toolCallId);
    } catch (RuntimeException failure) {
      // 判定失败按「未确认」放行：宁可多执行一次也不能因为快照读失败把正常调用全部拦死。
      return false;
    }
  }

  /** 057：写 PRE_TOOL 快照；异常只记日志，绝不改变执行路径。 */
  private void recordPreTool(ToolCallRequest call, String toolCallId, SableTool tool) {
    if (checkpointService == null) {
      return;
    }
    RunContext context = RunContext.current();
    if (context == null || context.runId() == null) {
      return;
    }
    try {
      checkpointService.preTool(
          context.runId(),
          toolCallId,
          call.name(),
          call.argumentsJson(),
          tool == null ? null : tool.executionAttributes());
    } catch (RuntimeException failure) {
      LOG.warn("PRE_TOOL 快照写入失败（不改变执行结果）：tool={}", safe(call.name()));
    }
  }

  /** 057：写 POST_TOOL_RESULT 快照；异常只记日志，绝不改变执行路径。 */
  private void recordPostToolResult(
      ToolCallRequest call, String toolCallId, SableTool tool, ToolResult result) {
    if (checkpointService == null) {
      return;
    }
    RunContext context = RunContext.current();
    if (context == null || context.runId() == null) {
      return;
    }
    try {
      checkpointService.postToolResult(
          context.runId(),
          toolCallId,
          call.name(),
          result,
          tool == null ? null : tool.executionAttributes());
    } catch (RuntimeException failure) {
      LOG.warn("POST_TOOL_RESULT 快照写入失败（不改变执行结果）：tool={}", safe(call.name()));
    }
  }

  private PreToolHookOutcome evaluatePreTool(
      String sessionId, ToolCallRequest call, String toolCallId, SableTool tool) {
    RunContext context = RunContext.current();
    String runId = context == null ? null : context.runId();
    String eventId = hookEventId("pre_tool", runId != null ? runId : sessionId, toolCallId);
    SideEffectClass sideEffect =
        tool == null || tool.executionAttributes() == null
            ? SideEffectClass.UNKNOWN
            : tool.executionAttributes().sideEffectClass();
    try {
      return lifecycleHookEngine.evaluatePreTool(
          new LifecycleHookEngine.PreToolHookRequest(
              eventId,
              runId,
              sessionId,
              TraceContext.traceId(),
              ProfileContext.current(),
              toolCallId,
              call.name(),
              sideEffect,
              call.argumentsJson()));
    } catch (RuntimeException failure) {
      return PreToolHookOutcome.deny(
          null, HookExecutionStatus.FAILED, "Hook 评估异常，已按 fail-closed 阻断", List.of());
    }
  }

  private void dispatchPostTool(
      String sessionId,
      ToolCallRequest call,
      String toolCallId,
      SableTool tool,
      ToolResult result,
      long durationMs,
      RunEvent finishedEvent) {
    if (lifecycleHookEngine == null) {
      return;
    }
    try {
      RunContext context = RunContext.current();
      String runId = context == null ? null : context.runId();
      String eventId = finishedEvent == null ? null : finishedEvent.eventId();
      SideEffectClass sideEffect =
          tool == null || tool.executionAttributes() == null
              ? SideEffectClass.UNKNOWN
              : tool.executionAttributes().sideEffectClass();
      lifecycleHookEngine.dispatchPostTool(
          new LifecycleHookEngine.PostToolHookRequest(
              eventId,
              runId,
              sessionId,
              TraceContext.traceId(),
              ProfileContext.current(),
              toolCallId,
              call.name(),
              sideEffect,
              ToolExecutionMode.REAL,
              result,
              durationMs));
    } catch (Throwable failure) {
      LOG.warn("POST_TOOL Hook 分发失败（不影响工具结果）：{}", safe(failure.getMessage()));
    }
  }

  /**
   * 033：无人值守入口绝不向终端提问或进入 WAITING_INPUT。
   *
   * <p>ask_user 与命中审批策略的工具调用都先按失败/拒绝落审计，再抛出终态信号，让 ReAct 循环立即终止。
   */
  private void failUnattendedIfNeeded(
      String sessionId, ToolCallRequest call, String toolCallId, long start) {
    boolean askUser = ASK_USER_TOOL.equals(call.name());
    InteractionPolicy effective = policy(RunContext.current());
    boolean approval = effective != null && effective.requiresApproval(call.name());
    if (!askUser && !approval) {
      return;
    }
    String message = "当前渠道不支持向用户提问或人工审批（无人值守模式）";
    ToolResult result = ToolResult.failure(message, false);
    // TOOL_STARTED 已由 executePipeline 发出；这里只补一条 DENIED 审计与唯一 TOOL_FINISHED。
    finishWithoutExecution(sessionId, call, toolCallId, result, start, ToolExecutionMode.DENIED);
    throw new UnattendedInteractionException(
        askUser ? "QUESTION" : "APPROVAL", call.name(), message);
  }

  private static boolean unattended(RunContext context) {
    if (context == null) {
      return false;
    }
    if (SingleRunService.ENTRY_POINT.equals(context.entryPoint())) {
      return true;
    }
    return Boolean.parseBoolean(System.getProperty("sableos.interaction.unattended", "false"));
  }

  private static String cancellationMessage() {
    RunContext context = RunContext.current();
    if (context == null
        || context.cancellationToken() == null
        || !context.cancellationToken().isCancelled()) {
      return null;
    }
    return context.cancellationToken().cause() == CancellationToken.Cause.TIMED_OUT
        ? "[DENIED:TIMED_OUT] 运行超过受理时限"
        : "[DENIED:CANCELLED] 运行已取消";
  }

  /**
   * 022：在已落审计与交互行收口之后，把取消 / 超时还原成原本的运行信号异常。
   *
   * <p>为什么不能省掉这一步：{@code AgentService} 正是靠 {@link RunCancelledException} / {@link
   * RunTimedOutException} 把运行收成 {@code CANCELLED} / {@code TIMED_OUT}。若改成返回一个失败结果， 调用链会继续走 ReAct
   * 的失败分支，终态就错了。
   *
   * <p>只用 {@link CancellationToken#cause()} 判类别、不调 {@code throwIfCancelled()}——后者抛出的消息与
   * 审计文案不同源，这里要保证「审计里写的」和「抛出去的是同一件事」。
   */
  private static void throwIfCancellationSignal(RunContext context) {
    if (context == null || context.cancellationToken() == null) {
      return;
    }
    if (context.cancellationToken().cause() == CancellationToken.Cause.TIMED_OUT) {
      throw new RunTimedOutException("运行超过受理时限");
    }
    throw new RunCancelledException("运行已取消");
  }

  /**
   * 022：交互运行中的工具执行。ask_user 与需审批动作在此挂起，其余保持既有执行语义。
   *
   * @param sessionId 会话标识
   * @param call 模型工具调用
   * @return 非挂起路径的工具结果
   * @throws RunSuspendException 需要人工答复或审批
   */
  public ToolResult executeInteractive(String sessionId, ToolCallRequest call) {
    RunContext context = RunContext.current();
    if (context == null || !context.interactiveEnabled() || unattended(context)) {
      return execute(sessionId, call);
    }
    ToolAuthorizationDecision decision = authorize(call.name(), null);
    if (!decision.allowed()) {
      return execute(sessionId, call);
    }
    if (ASK_USER_TOOL.equals(call.name())) {
      InteractionQuestionPayload payload = questionPayload(call.argumentsJson());
      if (payload != null) {
        throw new RunSuspendException(
            InteractionType.QUESTION, call, payload, null, toJson(payload));
      }
      return execute(sessionId, call);
    }
    InteractionPolicy policy = policy(context);
    if (policy.requiresApproval(call.name())) {
      ApprovalResolution resolution = resolveForApproval(call).orElse(null);
      if (resolution == null) {
        return auditedFailure(sessionId, call, "审批目标无法解析，拒绝执行", false);
      }
      throw new RunSuspendException(
          InteractionType.APPROVAL,
          call,
          null,
          resolution.target(),
          approvalPayload(resolution.target(), resolution.preview()));
    }
    return execute(sessionId, call);
  }

  /** 022：把已决定的人机交互回填为工具结果；批准动作走执行前复核。 */
  public ToolResult applyInteraction(
      String sessionId, ToolCallRequest call, RunInteraction interaction) {
    if (interaction == null) {
      return execute(sessionId, call);
    }
    if (interaction.status() == InteractionStatus.APPROVED) {
      return executeApproved(sessionId, call, interaction);
    }
    long start = System.currentTimeMillis();
    String toolCallId = toolCallId(call);
    SensitiveDataSanitizer.ToolArgumentSummary arguments =
        sanitizer.summarizeArguments(call.name(), call.argumentsJson());
    emitStarted(toolCallId, call.name(), arguments);
    ToolResult result;
    ToolExecutionMode mode;
    if (interaction.status() == InteractionStatus.ANSWERED) {
      // 035：ask_user 的答复回填只是一条结果，没有进入任何工具的 execute()，不能算作实际执行。
      result = ToolResult.success(answerText(interaction));
      mode = ToolExecutionMode.NOT_EXECUTED;
    } else if (interaction.status() == InteractionStatus.DENIED) {
      result = ToolResult.failure(denialMessage(interaction), false);
      mode = ToolExecutionMode.DENIED;
    } else {
      result = ToolResult.failure("交互请求未获有效决定：" + interaction.status(), false);
      mode = ToolExecutionMode.DENIED;
    }
    audit(sessionId, call, toolCallId, result, call.argumentsJson(), start, mode);
    emitFinished(toolCallId, call.name(), result, start);
    return result;
  }

  /** 022：批准后执行前复核取消、目标版本、021 授权与沙箱；通过后先落 DISPATCHING/UNKNOWN 再执行。 */
  private ToolResult executeApproved(
      String sessionId, ToolCallRequest call, RunInteraction interaction) {
    if (lifecycleHookEngine != null) {
      // 步骤 (3)：PRE_TOOL 必须在 021/022 执行前复检之前；放行不扩大审批范围。
      PreToolHookOutcome outcome =
          evaluatePreTool(sessionId, call, toolCallId(call), toolCatalog.find(call.name()));
      if (!outcome.allowed()) {
        closeInteraction(
            interaction, ExecutionPhase.PRE_EXEC, ExecutionOutcome.NONE, "HOOK_DENIED");
        return auditedFailure(
            sessionId, call, "[DENIED:HOOK_PRE_TOOL] " + outcome.denialReason(), false);
      }
    }
    ToolResult denied = recheckBeforeDispatch(sessionId, call, interaction);
    if (denied != null) {
      return denied;
    }
    Instant now = clock.instant();
    if (interactionStore != null
        && !interactionStore.casMarkDispatching(
            interaction.requestId(), interaction.version(), now)) {
      return auditedFailure(sessionId, call, "审批执行状态冲突，未执行", false);
    }
    ToolResult result;
    // 025：把已批准的文件绑定带进受保护提交临界区，由提交器在锁内按最新实盘重算后逐项比对，
    // 堵住「执行前复核通过 → 写盘前文件又被改」的时间窗。
    try (ApprovalBindingContext.Scope ignored =
        ApprovalBindingContext.open(
            ApprovalBinding.fromTargetVersionToken(
                    interaction.requestId(), interaction.targetVersion())
                .orElse(null))) {
      result = executePipeline(sessionId, call, null, false);
    }
    recordApprovedOutcome(call, interaction, result);
    return result;
  }

  /**
   * 022 的四道执行前复检（取消 → 授权 → 目标漂移 → 沙箱），顺序固定、不得重排。
   *
   * <p>抽成独立方法只为一件事：`executeApproved` 超过 80 行会被阿里 P3C 的 {@code MethodTooLongRule} 拦下。
   * 顺序与各分支的收口原因码保持原样，未做任何语义改动。
   *
   * @return 拒绝时的失败结果；全部通过返回 {@code null}（继续派发）
   */
  private ToolResult recheckBeforeDispatch(
      String sessionId, ToolCallRequest call, RunInteraction interaction) {
    RunContext context = RunContext.current();
    // 取消 / 超时：先收口交互行、落一条失败审计，再把异常抛给上层。
    // 此前这里直接 throwIfCancelled()，抛点位于 closeInteraction / auditedFailure 之前，
    // 结果是动作确实没执行，但交互行永久停在 PRE_EXEC、tool_invocations 一行都不落——
    // 「停住了」却没有留痕，与 022 FR-007 冲突，重启对账也捞不到这行。
    String cancellation = cancellationMessage();
    if (cancellation != null) {
      closeInteraction(
          interaction, ExecutionPhase.PRE_EXEC, ExecutionOutcome.NONE, "RUN_CANCELLED");
      auditedFailure(sessionId, call, cancellation, false);
      // 审计与交互行都已落库，异常语义保持原样：上层（AgentService）据此把运行收成 CANCELLED / TIMED_OUT。
      throwIfCancellationSignal(context);
    }
    ToolAuthorizationDecision decision = authorize(call.name(), null);
    if (!decision.allowed()) {
      closeInteraction(
          interaction, ExecutionPhase.PRE_EXEC, ExecutionOutcome.NONE, "AUTHORIZATION_REVOKED");
      return auditedFailure(sessionId, call, decision.message(), false);
    }
    ApprovalResolution current = resolveForApproval(call).orElse(null);
    if (current == null || drifted(interaction, current.target())) {
      closeInteraction(interaction, ExecutionPhase.PRE_EXEC, ExecutionOutcome.NONE, "TARGET_DRIFT");
      InteractionPolicy policy = policy(context);
      if (current != null && policy.repromptOnTargetDrift()) {
        // 042：重审时的预览按**当前**磁盘重算（解析器刚读过盘），新 requestId 自然带上新预览。
        throw new RunSuspendException(
            InteractionType.APPROVAL,
            call,
            null,
            current.target(),
            approvalPayload(current.target(), current.preview()));
      }
      return auditedFailure(sessionId, call, "审批目标已变化，拒绝执行", false);
    }
    if (sandboxChecker != null) {
      try {
        sandboxChecker.verifyBeforeDispatch(call.name(), call.argumentsJson(), current.target());
      } catch (RuntimeException denied) {
        closeInteraction(
            interaction, ExecutionPhase.PRE_EXEC, ExecutionOutcome.NONE, "SANDBOX_DENIED");
        return auditedFailure(sessionId, call, "审批后沙箱校验未通过，已拒绝执行", false);
      }
    }
    return null;
  }

  /** 批准后执行已发生：把 {@code tool_invocations.id} 与终态回写到交互行。 */
  private void recordApprovedOutcome(
      ToolCallRequest call, RunInteraction interaction, ToolResult result) {
    if (interactionStore == null) {
      return;
    }
    if (result.success()) {
      interactionStore.markExecutionConfirmed(
          interaction.requestId(),
          lookupInvocationId(call),
          ExecutionPhase.COMPLETED,
          clock.instant());
    } else {
      interactionStore.markExecutionClosed(
          interaction.requestId(),
          ExecutionPhase.COMPLETED,
          ExecutionOutcome.UNKNOWN,
          "EXECUTION_FAILED",
          clock.instant());
    }
  }

  private void closeInteraction(
      RunInteraction interaction, ExecutionPhase phase, ExecutionOutcome outcome, String reason) {
    if (interactionStore != null && interaction != null) {
      interactionStore.markExecutionClosed(
          interaction.requestId(), phase, outcome, reason, clock.instant());
    }
  }

  private ToolResult auditedFailure(
      String sessionId, ToolCallRequest call, String message, boolean retryable) {
    long start = System.currentTimeMillis();
    String toolCallId = toolCallId(call);
    SensitiveDataSanitizer.ToolArgumentSummary arguments =
        sanitizer.summarizeArguments(call.name(), call.argumentsJson());
    emitStarted(toolCallId, call.name(), arguments);
    ToolResult result = ToolResult.failure(message, retryable);
    audit(
        sessionId, call, toolCallId, result, call.argumentsJson(), start, ToolExecutionMode.DENIED);
    emitFinished(toolCallId, call.name(), result, start);
    return result;
  }

  private static String toolCallId(ToolCallRequest call) {
    return call.id() == null || call.id().isBlank() ? fallbackId(call) : call.id();
  }

  private InteractionPolicy policy(RunContext context) {
    InteractionPolicy fromRun = context == null ? null : context.interactionPolicy();
    return fromRun == null ? interactionPolicy : fromRun;
  }

  private Long lookupInvocationId(ToolCallRequest call) {
    if (invocationIdLookup == null) {
      return null;
    }
    RunContext context = RunContext.current();
    String runId = context == null ? null : context.runId();
    return invocationIdLookup.findLatestId(runId, toolCallId(call));
  }

  /**
   * 042：一次解析出目标与预览，供挂起与重审共用。
   *
   * <p>不再分两次调 {@code resolve()} 与「取预览」：拆开就多一次文件读，且两次读之间文件能被改， 审批人看到的 diff 与批准绑定的 diff 会不同源（正是 022 /
   * 025 要堵的时间窗）。
   */
  private Optional<ApprovalResolution> resolveForApproval(ToolCallRequest call) {
    if (targetVersionResolver == null) {
      return Optional.empty();
    }
    return targetVersionResolver.resolveForApproval(call.name(), call.argumentsJson());
  }

  /**
   * 042：审批挂起载荷。有预览时是「目标字段 + 预览字段」的对象，没有时保持 022 的裸 {@link ResolvedTarget} JSON。
   *
   * <p>兼容性要点：022 的挂起载荷往返用例（{@code ToolExecutorApprovalTest}）喂的是假解析器，走不到预览分支， 所以那里读到的仍是裸目标
   * JSON；生产文件工具才多出预览键。
   */
  private static String approvalPayload(ResolvedTarget target, ApprovalPreview preview) {
    if (preview == null) {
      return toJson(target);
    }
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("toolName", target.toolName());
    payload.put("logicalTarget", target.logicalTarget());
    payload.put("resolvedTarget", target.resolvedTarget());
    payload.put("targetVersion", target.targetVersion());
    payload.put("paramsHash", target.paramsHash());
    payload.put("paramsSummary", target.paramsSummary());
    payload.put("redacted", target.redacted());
    payload.put("diffPreview", preview.diffPreview());
    payload.put("diffPreviewTruncated", preview.truncated());
    payload.put("diffPreviewRedacted", preview.redacted());
    payload.put("diffFingerprint", preview.diffFingerprint());
    return toJson(payload);
  }

  private static boolean drifted(RunInteraction interaction, ResolvedTarget current) {
    if (interaction == null || current == null) {
      return true;
    }
    if (interaction.targetVersion() != null
        && !interaction.targetVersion().equals(current.targetVersion())) {
      return true;
    }
    if (interaction.paramsHash() != null
        && !interaction.paramsHash().equals(current.paramsHash())) {
      return true;
    }
    return interaction.resolvedTarget() != null
        && !interaction.resolvedTarget().equals(current.resolvedTarget());
  }

  private static InteractionQuestionPayload questionPayload(String argumentsJson) {
    try {
      JsonNode node =
          argumentsJson == null || argumentsJson.isBlank()
              ? MAPPER.createObjectNode()
              : MAPPER.readTree(argumentsJson);
      String prompt = text(node, "question");
      if (prompt == null || prompt.isBlank()) {
        prompt = text(node, "prompt");
      }
      if (prompt == null || prompt.isBlank()) {
        return null;
      }
      List<String> options = new ArrayList<>();
      JsonNode optionsNode = node.path("options");
      if (optionsNode.isArray()) {
        optionsNode.forEach(item -> options.add(item.asText()));
      }
      boolean allowNote = !node.has("allowNote") || node.path("allowNote").asBoolean(true);
      return new InteractionQuestionPayload(prompt, options, allowNote, text(node, "noteLabel"));
    } catch (JsonProcessingException e) {
      return null;
    }
  }

  private static String text(JsonNode node, String field) {
    JsonNode value = node.path(field);
    return value.isTextual() ? value.asText() : null;
  }

  private static String answerText(RunInteraction interaction) {
    List<String> parts = new ArrayList<>();
    try {
      if (interaction.decisionPayloadJson() != null
          && !interaction.decisionPayloadJson().isBlank()) {
        JsonNode node = MAPPER.readTree(interaction.decisionPayloadJson());
        for (String field : List.of(FIELD_SELECTED_OPTION, FIELD_ANSWER_TEXT, FIELD_NOTE)) {
          String value = text(node, field);
          if (value != null && !value.isBlank()) {
            parts.add(value);
          }
        }
      }
    } catch (JsonProcessingException ignored) {
      parts.clear();
    }
    if (parts.isEmpty() && interaction.decisionNote() != null) {
      parts.add(interaction.decisionNote());
    }
    return parts.isEmpty() ? "已收到答复" : String.join("\n", parts);
  }

  private static String denialMessage(RunInteraction interaction) {
    String note = interaction.decisionNote();
    return (note == null || note.isBlank()) ? "审批已拒绝" : "审批已拒绝：" + note;
  }

  private static String toJson(Object value) {
    try {
      return MAPPER.writeValueAsString(value);
    } catch (JsonProcessingException e) {
      return "{}";
    }
  }

  /** 021：执行前授权裁决。没有授权服务或没有当前 Profile（纯单测 / 轻量上下文）时放行，保持既有行为。 */
  private ToolAuthorizationDecision authorize(String toolName, ToolGrant grantOverride) {
    if (authorizationService == null) {
      return ToolAuthorizationDecision.allow();
    }
    Profile profile = ProfileContext.current();
    if (profile == null) {
      return ToolAuthorizationDecision.allow();
    }
    ToolGrant effective = ToolGrant.effectiveFor(profile);
    if (grantOverride != null) {
      effective = effective.restrictTo(grantOverride);
    }
    return authorizationService.authorizeExecution(profile, effective, toolName);
  }

  /**
   * 在「当前 Agent + 当前工具调用 + 当前任务工作区 + 增量输出发布口」上下文里执行工具。
   *
   * <p>Agent 名来自 {@link ProfileContext#current()}（第 30 节 per-agent 记忆）；工具调用标识供工具把「本次结果绑定的版本」 按
   * {@code toolCallId} 带出（044）；任务工作区来自当前运行的 {@code ACTIVE} 绑定（025 FR-006）；发布口（045）只在有 {@link
   * RunContext} 与 {@code RunEventSink} 时安装，因此「没有运行事件口就零发布」由这一处决定，工具自己不做判断。 执行的线程就是真正跑 {@code
   * execute()} 的线程（并行派发时是工作线程），四者执行完（含异常）一律恢复原值，避免线程复用串台。
   *
   * @param toolCallId 本次工具调用标识，随每条 {@code TOOL_OUTPUT} 下发
   * @param toolName 工具名
   * @param action 实际执行体
   * @return 工具结果
   */
  private ToolResult withAgentContext(
      String toolCallId, String toolName, Supplier<ToolResult> action) {
    Profile profile = ProfileContext.current();
    ToolExecutionContext.setAgentName(profile == null ? null : profile.name());
    // 049（N-8）：保存并恢复进入前的值，而不是无条件 clear()。嵌套执行（023 委派在同一条线程上再进
    // ToolExecutor）时，内层退出后外层必须拿回自己的 toolCallId——否则外层后续的工具结果会丢掉版本绑定。
    String previousToolCallId = ToolInvocationContext.currentToolCallId();
    ToolInvocationContext.setToolCallId(toolCallId);
    try (com.sableos.core.filechange.TaskWorkspaceContext.Scope ignored =
            com.sableos.core.filechange.TaskWorkspaceContext.open(resolveTaskWorkspace());
        ToolOutputContext.Scope ignoredOutput =
            ToolOutputContext.open(outputPublisher(toolCallId, toolName))) {
      return action.get();
    } finally {
      // 与 ToolOutputContext.Scope 同一口径：恢复原值（null 即移除）。
      ToolInvocationContext.restore(previousToolCallId);
      ToolExecutionContext.clear();
    }
  }

  /** 045：当前运行事件口可用时才建发布口；无运行上下文 / 无 sink 时返回 null（工具侧据此零发布）。 */
  private ToolOutputPublisher outputPublisher(String toolCallId, String toolName) {
    RunContext context = RunContext.current();
    if (context == null || context.eventSink() == null) {
      return null;
    }
    return new RunEventToolOutputPublisher(context.eventSink(), toolCallId, toolName, sanitizer);
  }

  /**
   * 当前运行绑定的活动任务工作区。
   *
   * <p>已由外层绑定（并行派发 / 子运行经 {@code RuntimeContextSnapshot} 传播）时不覆盖；没有存储或没有运行上下文时返回 null
   * ——即「不收紧」，沙箱边界照旧。
   */
  private com.sableos.core.filechange.TaskWorkspace resolveTaskWorkspace() {
    com.sableos.core.filechange.TaskWorkspace current =
        com.sableos.core.filechange.TaskWorkspaceContext.current();
    if (current != null || taskWorkspaceStore == null) {
      return current;
    }
    RunContext context = RunContext.current();
    String runId = context == null ? null : context.runId();
    if (runId == null || runId.isBlank()) {
      return null;
    }
    return taskWorkspaceStore.findActiveByRunId(runId).orElse(null);
  }

  /**
   * 每次工具调用留一行主线日志：会话 id 走 MDC（由 {@code AgentService} 投影），这里只补工具名、成败与耗时， 使「一次触发」能在众多行里被串起来（课件 28 节
   * §2.4）。
   */
  private static void logOutcome(String toolName, ToolResult result, long start) {
    long elapsedMs = System.currentTimeMillis() - start;
    if (result.success()) {
      LOG.info("工具调用成功：tool={} 耗时={}ms", safe(toolName), elapsedMs);
    } else {
      LOG.warn(
          "工具调用失败：tool={} 耗时={}ms reason={}",
          safe(toolName),
          elapsedMs,
          safe(result.errorMessage()));
    }
  }

  /** CRLF 净化（保持 replaceAll 字面形态，findsecbugs 只认这种写法；勿改成 Pattern/Matcher）。 */
  private static String safe(String value) {
    return (value == null) ? null : value.replaceAll("[\r\n]", "_");
  }

  /** 入参为空/空白视为空对象（工具自行处理空入参），不算解析失败。 */
  private static JsonNode parseArguments(String argumentsJson) throws JsonProcessingException {
    if (argumentsJson == null || argumentsJson.isBlank()) {
      return MAPPER.createObjectNode();
    }
    return MAPPER.readTree(argumentsJson);
  }

  private void audit(
      String sessionId,
      ToolCallRequest call,
      String toolCallId,
      ToolResult result,
      String inputJson,
      long start,
      ToolExecutionMode executionMode) {
    String resultJson = result.success() ? result.content() : null;
    String errorMessage = result.success() ? null : result.errorMessage();
    long durationMs = System.currentTimeMillis() - start;
    RunContext context = RunContext.current();
    String runId = (context == null) ? null : context.runId();
    // 021：始终走十参契约，DENIED / REAL 与 tool_call_id 才能落到 018 V8 的三列；无运行上下文时 runId 为 null。
    auditor.record(
        new ToolInvocationAuditEntry(
            sessionId,
            runId,
            toolCallId,
            executionMode,
            call.name(),
            inputJson,
            resultJson,
            result.success(),
            errorMessage,
            durationMs));
  }

  private void emitStarted(
      String toolCallId, String toolName, SensitiveDataSanitizer.ToolArgumentSummary arguments) {
    RunContext context = RunContext.current();
    if (context == null || context.eventSink() == null) {
      return;
    }
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("toolCallId", toolCallId);
    payload.put("toolName", toolName);
    payload.put("turn", context.turn());
    payload.put("argumentKeys", arguments.keys());
    payload.put("argumentPreview", arguments.preview());
    payload.put("redacted", arguments.redacted());
    context.eventSink().emit(RunEventType.TOOL_STARTED, payload);
  }

  private RunEvent emitFinished(String toolCallId, String toolName, ToolResult result, long start) {
    RunContext context = RunContext.current();
    if (context == null || context.eventSink() == null) {
      return null;
    }
    SensitiveDataSanitizer.ToolResultSummary summary =
        sanitizer.summarizeToolResult(toolName, result);
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("toolCallId", toolCallId);
    payload.put("toolName", toolName);
    payload.put("turn", context.turn());
    payload.put("success", result.success());
    payload.put("durationMs", System.currentTimeMillis() - start);
    payload.put("summary", summary.summary());
    payload.put("truncated", summary.truncated());
    payload.put("redacted", summary.redacted());
    return context.eventSink().emit(RunEventType.TOOL_FINISHED, payload);
  }

  private static String fallbackId(ToolCallRequest call) {
    String runId = RunContext.currentRunId();
    String prefix = runId == null ? "local" : runId;
    return "call-" + prefix + "-" + call.name();
  }

  /**
   * 029：生成 Hook 事件标识，并压到 {@code hook_executions.event_id} 的 128 字符列宽内。
   *
   * <p>toolCallId 来自模型，长度不受控；直接拼接会撞列宽导致 PRE_TOOL 全员 fail-closed。超长时保留可读前缀 + 稳定散列后缀。
   */
  private static String hookEventId(String point, String scope, String toolCallId) {
    String raw = point + ":" + (scope == null ? "unknown" : scope) + ":" + toolCallId;
    if (raw.length() <= MAX_HOOK_EVENT_ID_CHARS) {
      return raw;
    }
    String suffix = Integer.toHexString(raw.hashCode());
    int prefixLength = MAX_HOOK_EVENT_ID_CHARS - suffix.length() - 1;
    return raw.substring(0, prefixLength) + "#" + suffix;
  }
}
