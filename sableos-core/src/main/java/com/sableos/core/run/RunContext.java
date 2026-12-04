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
