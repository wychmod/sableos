package com.sableos.core.run;

import com.sableos.core.profile.ProfileContext;
import com.sableos.core.tool.ToolGrant;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** 当前线程正在执行的运行。普通 ThreadLocal，关闭时恢复原值。 */
public final class RunContext {

  private static final ThreadLocal<RunContext> CURRENT = new ThreadLocal<>();

  private final String runId;
  private final String parentRunId;
  private final String sessionId;
  private final String entryPoint;
  private final RunMode mode;
  private volatile Instant deadlineAt;
  private final CancellationToken cancellationToken;
  private final RunEventSink eventSink;
  private final AtomicBoolean textEmitted = new AtomicBoolean();
  private final AtomicInteger turn = new AtomicInteger(1);

  /** 022：Web 交互运行显式开启；默认关闭保持 018 既有行为。 */
  private volatile boolean interactiveEnabled;

  /** 022：等人类输入的独立期限；null 表示使用配置默认值。 */
  private volatile java.time.Duration waitTimeout;

  /** 022：本次运行的交互策略。 */
  private volatile com.sableos.core.interaction.InteractionPolicy interactionPolicy;

  /** 022：已累计的活跃执行时长（毫秒），只含已结束的活动段，等待期不计入。 */
  private volatile long activeElapsedMs;

  /** 022：本次运行的活跃预算（毫秒）。0 表示尚未写入，调用方回落 60 秒。 */
  private volatile long activeBudgetMs;

  /**
   * 051：本轮用户点名的已绑定 Skill（绑定目录名，去重保序）。
   *
   * <p>挂在运行上下文而不是会话上，是因为它天生就是「单轮」语义：一个运行生命周期结束即失效，不会被写进 {@code
   * sessions.messages_json}，也不需要任何清空动作。默认空表 = 模型按绑定清单自主选择（改动前行为）。
   */
  private volatile java.util.List<String> selectedSkills = java.util.List.of();

  /**
   * 058：恢复时缺结果、需要在模型可见副本里补中断说明的调用标识。
   *
   * <p>挂在运行上下文而不是会话上：它天生是「这一次恢复」的语义，会话历史一个字节都不改；重复恢复也不会重复补写， 因为说明是组装提示词时按标识现算的，从不落库。默认空集 = 不做任何补写（与
   * 057 行为一致）。
   */
  private volatile java.util.Set<String> resumeNoticeToolCallIds = java.util.Set.of();

  /** 022：当前活动段起点（epoch 毫秒）。0 表示不在活动段（等待或尚未开始）。 */
  private volatile long segmentStartedAtEpochMs;

  /**
   * 021：本次运行的工具授权。为 null 时按 Profile 派生（前向兼容）；审批 / 委派 / Hook 等后续规格通过 {@link #narrowToolGrant}
   * 原子收窄，执行期每次调用读取最新值。
   */
  private final AtomicReference<ToolGrant> toolGrant = new AtomicReference<>();

  public RunContext(
      String runId,
      String parentRunId,
      String sessionId,
      String entryPoint,
      RunMode mode,
      Instant deadlineAt,
      CancellationToken cancellationToken,
      RunEventSink eventSink) {
    this.runId = runId;
    this.parentRunId = parentRunId;
    this.sessionId = sessionId;
    this.entryPoint = entryPoint;
    this.mode = mode == null ? RunMode.NORMAL : mode;
    this.deadlineAt = deadlineAt;
    this.cancellationToken = cancellationToken;
    this.eventSink = eventSink;
  }

  public String runId() {
    return runId;
  }

  public String parentRunId() {
    return parentRunId;
  }

  public String sessionId() {
    return sessionId;
  }

  public String entryPoint() {
    return entryPoint;
  }

  public RunMode mode() {
    return mode;
  }

  public Instant deadlineAt() {
    return deadlineAt;
  }

  /** 022：恢复时按剩余活动预算刷新本段截止时间。 */
  public void deadlineAt(Instant next) {
    this.deadlineAt = next;
  }

  public CancellationToken cancellationToken() {
    return cancellationToken;
  }

  public RunEventSink eventSink() {
    return eventSink;
  }

  public boolean hasEmittedText() {
    return textEmitted.get();
  }

  public void markTextEmitted() {
    textEmitted.set(true);
  }

  public int turn() {
    return turn.get();
  }

  public void turn(int value) {
    turn.set(Math.max(value, 1));
  }

  public boolean interactiveEnabled() {
    return interactiveEnabled;
  }

  public void interactiveEnabled(boolean enabled) {
    this.interactiveEnabled = enabled;
  }

  public java.time.Duration waitTimeout() {
    return waitTimeout;
  }

  public void waitTimeout(java.time.Duration value) {
    this.waitTimeout = value;
  }

  public com.sableos.core.interaction.InteractionPolicy interactionPolicy() {
    return interactionPolicy;
  }

  public void interactionPolicy(com.sableos.core.interaction.InteractionPolicy value) {
    this.interactionPolicy = value;
  }

  public long activeElapsedMs() {
    return activeElapsedMs;
  }

  public void activeElapsedMs(long value) {
    this.activeElapsedMs = Math.max(0L, value);
  }

  public long activeBudgetMs() {
    return activeBudgetMs;
  }

  public void activeBudgetMs(long value) {
    this.activeBudgetMs = Math.max(0L, value);
  }

  public long segmentStartedAtEpochMs() {
    return segmentStartedAtEpochMs;
  }

  public void segmentStartedAtEpochMs(long value) {
    this.segmentStartedAtEpochMs = Math.max(0L, value);
  }

  /**
   * 截至 {@code nowEpochMs} 的活跃耗时：已结束活动段加上当前未关闭的活动段。
   *
   * @param nowEpochMs 当前时刻的 epoch 毫秒
   * @return 不含等待期的累计毫秒
   */
  public long currentActiveElapsedMs(long nowEpochMs) {
    long elapsed = activeElapsedMs;
    if (segmentStartedAtEpochMs > 0L && nowEpochMs > segmentStartedAtEpochMs) {
      elapsed += nowEpochMs - segmentStartedAtEpochMs;
    }
    return elapsed;
  }

  /**
   * 051：本轮点名的 Skill 名（不可变，默认空表）。
   *
   * <p>返回只读副本而不是字段本身：字段虽然只存 {@link java.util.List#copyOf} 的结果，但对外暴露字段引用
   * 会让「只读」变成调用方需要相信的约定，而不是类型层面的保证。
   */
  public java.util.List<String> selectedSkills() {
    return java.util.List.copyOf(selectedSkills);
  }

  /**
   * 051：设置本轮点名的 Skill。
   *
   * <p>传 {@code null} 或空表等价于「未点名」。调用方须在受理之后、组装提示之前设置一次；运行上下文销毁即失效， 因此下一轮普通提问自然回到自动选择。
   *
   * @param skills 已通过绑定校验的目录名（去重保序）
   */
  public void selectedSkills(java.util.List<String> skills) {
    this.selectedSkills =
        (skills == null || skills.isEmpty()) ? java.util.List.of() : java.util.List.copyOf(skills);
  }

  /**
   * 058：本次恢复需要补中断说明的调用标识（不可变副本，默认空集）。
   *
   * @return 调用标识集合
   */
  public java.util.Set<String> resumeNoticeToolCallIds() {
    return java.util.Set.copyOf(resumeNoticeToolCallIds);
  }

  /**
   * 058：设置本次恢复需要补中断说明的调用标识。
   *
   * <p>传 null 或空集等价于「不补写」。调用方须在恢复受理之后、组装提示之前设置一次；运行上下文销毁即失效。
   *
   * @param toolCallIds 缺结果的调用标识
   */
  public void resumeNoticeToolCallIds(java.util.Set<String> toolCallIds) {
    this.resumeNoticeToolCallIds =
        (toolCallIds == null || toolCallIds.isEmpty())
            ? java.util.Set.of()
            : java.util.Set.copyOf(toolCallIds);
  }

  /** 021：当前运行的工具授权；未显式设置时返回 null（调用方按 Profile 派生）。 */
  public ToolGrant toolGrant() {
    return toolGrant.get();
  }

  /** 021：设置本次运行的工具授权（初始化或整体替换）。 */
  public void toolGrant(ToolGrant grant) {
    toolGrant.set(grant);
  }

  /** 021：原子收窄本次运行授权。传入 {@code narrower} 返回的新授权必须仍是旧授权的子集语义由调用方保证； 这里用 CAS 防止两个并发收窄互相覆盖。 */
  public ToolGrant narrowToolGrant(java.util.function.UnaryOperator<ToolGrant> narrower) {
    return toolGrant.updateAndGet(
        current ->
            narrower.apply(
                current != null ? current : ToolGrant.fromProfile(ProfileContext.current())));
  }

  /** 当前运行；没有上下文时返回 null。 */
  public static RunContext current() {
    return CURRENT.get();
  }

  /** 当前 runId；没有上下文时返回 null。 */
  public static String currentRunId() {
    RunContext current = CURRENT.get();
    return current == null ? null : current.runId;
  }

  /** 安装运行上下文，关闭时恢复。传入 null 表示本作用域内没有运行。 */
  public static Scope open(RunContext context) {
    RunContext previous = CURRENT.get();
    if (context == null) {
      CURRENT.remove();
    } else {
      CURRENT.set(context);
    }
    return new Scope(previous);
  }

  /** 运行上下文作用域。 */
  public static final class Scope implements AutoCloseable {

    private final RunContext previous;

    private Scope(RunContext previous) {
      this.previous = previous;
    }

    @Override
    public void close() {
      if (previous == null) {
        CURRENT.remove();
      } else {
        CURRENT.set(previous);
      }
    }
  }
}
