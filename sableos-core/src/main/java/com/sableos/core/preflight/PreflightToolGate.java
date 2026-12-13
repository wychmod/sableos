package com.sableos.core.preflight;

import com.sableos.core.run.CancellationToken;
import com.sableos.core.run.RunContext;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.SideEffectClass;
import com.sableos.core.tool.ToolExecutionMode;
import com.sableos.core.tool.ToolResult;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

/**
 * 试跑工具闸口（030）：位于 021 授权、022 审批与 PRE_TOOL 之后、真实执行之前。
 *
 * <p>只有 {@link PreflightExecution#REAL} 才让 {@code ToolExecutor} 真正调用 {@code
 * tool.execute}；模拟与跳过只回填可读结果并 落对应 {@link ToolExecutionMode} 审计。外发通知在具备隔离映射与端口时走受控测试投递，每 {@code
 * runId} 只取得一次发送资格。
 *
 * <p>判定只读 {@link RunContext#mode()}，绝不使用共享 traceId。没有试跑上下文或未装配策略时返回 {@link Optional#empty()}，
 * 旧构造行为完全不变。
 */
@SuppressFBWarnings(
    value = "EI_EXPOSE_REP2",
    justification =
        "确认误报：策略、存储与投递端口都是注入的只读协作者引用，本类不返回它们、也不暴露其内部集合；" + "撤销条件：新增暴露上述字段的 getter 或 public 字段。")
public final class PreflightToolGate {

  private static final String TOOL_NOTIFY = "notify";
  private static final String REASON_DUPLICATE_DELIVERY = "TEST_DELIVERY_ALREADY_REQUESTED";
  private static final String REASON_NO_MAPPING = "TEST_TARGET_UNMAPPED";
  private static final String REASON_NO_PORT = "TEST_DELIVERY_PORT_MISSING";
  private static final String REASON_CANCELLED = "RUN_CANCELLED";
  private static final String REASON_TIMED_OUT = "RUN_DEADLINE_EXCEEDED";

  private final PreflightPolicy policy;
  private final PreflightStore store;
  private final PreflightTestDelivery deliveryPort;
  private final SensitiveDataSanitizer sanitizer;
  private final Clock clock;

  public PreflightToolGate(
      PreflightPolicy policy,
      PreflightStore store,
      PreflightTestDelivery deliveryPort,
      SensitiveDataSanitizer sanitizer,
      Clock clock) {
    this.policy = policy;
    this.store = store;
    this.deliveryPort = deliveryPort;
    this.sanitizer =
        sanitizer == null ? new SensitiveDataSanitizer(java.util.List.of()) : sanitizer;
    this.clock = clock == null ? Clock.systemUTC() : clock;
  }

  /**
   * 裁决一次工具调用。
   *
   * @param sessionId 会话标识（审计与投递关联）
   * @param toolCallId 工具调用标识
   * @param callName 模型请求的工具名
   * @param argumentsJson 原始入参
   * @param tool 已解析的工具；未注册时为 null
   * @return 非试跑运行或未装配策略时为空
   */
  public Optional<Result> evaluate(
      String sessionId, String toolCallId, String callName, String argumentsJson, SableTool tool) {
    if (policy == null) {
      return Optional.empty();
    }
    RunContext context = RunContext.current();
    if (context == null || context.mode() != com.sableos.core.run.RunMode.PREFLIGHT) {
      return Optional.empty();
    }
    // 059：评测运行复用 PREFLIGHT 的运行语义，但工具有题目自己的白名单；试跑策略不参与，
    // 否则 read_file 会被 read-allowlist 判成 SKIPPED，评测永远拿不到读取证据。
    if (com.sableos.core.eval.EvalRuns.isEval(context)) {
      return Optional.empty();
    }
    if (halted(context)) {
      return Optional.of(skipped(haltedReason(context)));
    }
    SideEffectClass sideEffect =
        tool == null || tool.executionAttributes() == null
            ? SideEffectClass.UNKNOWN
            : tool.executionAttributes().sideEffectClass();
    boolean readOnly = tool != null && tool.executionAttributes().readOnly();
    PreflightDecision decision =
        policy.decide(new PreflightToolContext(callName, sideEffect, readOnly, argumentsJson));
    if (decision.execution() == PreflightExecution.DENIED) {
      return Optional.of(
          new Result(
              ToolExecutionMode.DENIED,
              ToolResult.failure("[DENIED:PREFLIGHT] " + decision.reason(), false),
              false));
    }
    if (decision.execution() == PreflightExecution.SKIPPED) {
      return Optional.of(skipped(decision.reason()));
    }
    if (TOOL_NOTIFY.equals(callName)) {
      return Optional.of(
          handleNotify(
              context,
              sessionId,
              toolCallId,
              argumentsJson,
              decision.execution() == PreflightExecution.REAL,
              decision.reason()));
    }
    if (decision.execution() == PreflightExecution.SIMULATED) {
      return Optional.of(simulated(decision.reason()));
    }
    return Optional.of(new Result(ToolExecutionMode.REAL, null, true));
  }

  private Result handleNotify(
      RunContext context,
      String sessionId,
      String toolCallId,
      String argumentsJson,
      boolean deliveryAllowed,
      String denialReason) {
    String channel = text(argumentsJson, "channel");
    String rawContent = text(argumentsJson, "content");
    // 只计算一次：报告正文与测试接收器正文必须是同一份脱敏且 ≤32 KiB 的文本。
    PreflightPreview preview = boundedPreview(rawContent);
    observeNotify(toolCallId, channel, preview);
    String alias = policy.targetAlias(activeProfileName(), channelOrDefault(channel));
    if (store == null) {
      return simulated(REASON_NO_PORT);
    }
    if (!deliveryAllowed || deliveryPort == null || alias == null) {
      return recordWithoutSend(context, toolCallId, alias, deliveryAllowed, denialReason);
    }
    if (!store.claimTestDelivery(context.runId(), toolCallId, alias, clock.instant())) {
      return duplicate(toolCallId);
    }
    Instant deadline = context.deadlineAt();
    if (deadline != null && !clock.instant().isBefore(deadline)) {
      store.settleTestDelivery(
          context.runId(),
          toolCallId,
          new TestDeliveryResult(TestDeliveryStatus.FAILED, toolCallId, alias, REASON_TIMED_OUT));
      return skipped(REASON_TIMED_OUT);
    }
    PreflightTestDelivery.TestDeliveryOutcome outcome =
        deliver(
            sessionId,
            toolCallId,
            channel,
            preview == null ? null : preview.text(),
            deadline,
            alias);
    TestDeliveryStatus status =
        (outcome == null || outcome.status() == null)
            ? TestDeliveryStatus.UNKNOWN
            : outcome.status();
    String reason = outcome == null ? null : outcome.reason();
    String resolvedAlias =
        outcome == null || outcome.targetAlias() == null ? alias : outcome.targetAlias();
    store.settleTestDelivery(
        context.runId(),
        toolCallId,
        new TestDeliveryResult(status, toolCallId, resolvedAlias, reason));
    return deliveredResult(status, reason);
  }

  private void observeNotify(String toolCallId, String channel, PreflightPreview preview) {
    PreflightRuntime.Sink sink = PreflightRuntime.current();
    if (sink == null) {
      return;
    }
    sink.plannedChannel(toolCallId, channelOrDefault(channel), null);
    if (preview != null && preview.text() != null && !preview.text().isBlank()) {
      sink.preview(preview);
    }
  }

  /** 写入报告与投递测试接收器共用的正文：先脱敏，再按 UTF-8 32 KiB 截断。 */
  private PreflightPreview boundedPreview(String content) {
    if (content == null) {
      return null;
    }
    if (content.isEmpty()) {
      return new PreflightPreview("", false);
    }
    String sanitized = sanitizer.sanitize(content).text();
    PreflightTexts.Truncated bounded =
        PreflightTexts.truncateUtf8(sanitized, PreflightTexts.PREVIEW_MAX_BYTES);
    return new PreflightPreview(bounded.text(), bounded.truncated());
  }

  private Result recordWithoutSend(
      RunContext context,
      String toolCallId,
      String alias,
      boolean deliveryAllowed,
      String denialReason) {
    TestDeliveryResult withoutSend =
        new TestDeliveryResult(
            deliveryAllowed ? TestDeliveryStatus.FAILED : TestDeliveryStatus.SIMULATED,
            toolCallId,
            alias,
            !deliveryAllowed ? denialReason : (alias == null ? REASON_NO_MAPPING : REASON_NO_PORT));
    boolean recorded =
        store.recordTestDeliveryWithoutSend(context.runId(), toolCallId, withoutSend);
    if (!recorded) {
      return duplicate(toolCallId);
    }
    return deliveryAllowed
        ? new Result(
            ToolExecutionMode.SKIPPED,
            ToolResult.failure("测试投递未发送：" + safeReason(withoutSend.reason()), false),
            false)
        : simulated(withoutSend.reason());
  }

  private PreflightTestDelivery.TestDeliveryOutcome deliver(
      String sessionId,
      String toolCallId,
      String channel,
      String content,
      Instant deadline,
      String alias) {
    try {
      return deliveryPort.deliver(
          new PreflightTestDelivery.DeliveryRequest(
              RunContext.current().runId(),
              sessionId,
              toolCallId,
              activeProfileName(),
              channelOrDefault(channel),
              content,
              deadline));
    } catch (RuntimeException failure) {
      return new PreflightTestDelivery.TestDeliveryOutcome(
          TestDeliveryStatus.UNKNOWN, alias, "TEST_DELIVERY_UNCERTAIN");
    }
  }

  private static Result deliveredResult(TestDeliveryStatus status, String reason) {
    // 035：试跑测试投递由本闸口直接完成，没有经过 notify 工具的 execute()，不能据此算作工具实际执行。
    if (status == TestDeliveryStatus.DELIVERED) {
      return new Result(ToolExecutionMode.NOT_EXECUTED, ToolResult.success("测试接收器已确认"), false);
    }
    String summary = reason == null ? status.name() : reason;
    return new Result(
        ToolExecutionMode.NOT_EXECUTED, ToolResult.failure("测试投递未送达：" + summary, false), false);
  }

  private static String activeProfileName() {
    com.sableos.core.profile.Profile profile = com.sableos.core.profile.ProfileContext.current();
    return profile == null ? null : profile.name();
  }

  private Result duplicate(String toolCallId) {
    return new Result(
        ToolExecutionMode.SKIPPED,
        ToolResult.success("[PREFLIGHT:SKIPPED] 本次运行已处理过测试投递，不重复发送：" + toolCallId),
        false);
  }

  private Result simulated(String reason) {
    return new Result(
        ToolExecutionMode.SIMULATED,
        ToolResult.success("[PREFLIGHT:SIMULATED] 已模拟，未产生真实副作用：" + safeReason(reason)),
        false);
  }

  private Result skipped(String reason) {
    return new Result(
        ToolExecutionMode.SKIPPED,
        ToolResult.success("[PREFLIGHT:SKIPPED] 已跳过，未产生真实副作用：" + safeReason(reason)),
        false);
  }

  private boolean halted(RunContext context) {
    CancellationToken token = context.cancellationToken();
    if (token != null && token.isCancelled()) {
      return true;
    }
    Instant deadline = context.deadlineAt();
    return deadline != null && !clock.instant().isBefore(deadline);
  }

  private static String haltedReason(RunContext context) {
    CancellationToken token = context.cancellationToken();
    return token != null && token.cause() == CancellationToken.Cause.TIMED_OUT
        ? REASON_TIMED_OUT
        : REASON_CANCELLED;
  }

  private String safeReason(String reason) {
    if (reason == null) {
      return "UNSPECIFIED";
    }
    return sanitizer.sanitizeForLog(reason);
  }

  private static String channelOrDefault(String channel) {
    return (channel == null || channel.isBlank()) ? "default" : channel;
  }

  private static String text(String argumentsJson, String field) {
    if (argumentsJson == null || argumentsJson.isBlank()) {
      return null;
    }
    try {
      com.fasterxml.jackson.databind.JsonNode node =
          new com.fasterxml.jackson.databind.ObjectMapper().readTree(argumentsJson);
      com.fasterxml.jackson.databind.JsonNode value = node.path(field);
      return value.isTextual() ? value.asText() : null;
    } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {
      return null;
    }
  }

  /**
   * 一次闸口结果。
   *
   * @param auditMode 落 {@code tool_invocations} 的执行方式
   * @param result 直接回填的结果；{@code executeTool} 为 true 时为 null
   * @param executeTool 是否允许真正调用 {@code tool.execute}
   */
  public record Result(ToolExecutionMode auditMode, ToolResult result, boolean executeTool) {

    public Result {
      auditMode = (auditMode == null) ? ToolExecutionMode.REAL : auditMode;
    }
  }
}
