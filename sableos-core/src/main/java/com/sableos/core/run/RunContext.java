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
  private final Instant deadlineAt;
  private final CancellationToken cancellationToken;
  private final RunEventSink eventSink;
  private final AtomicBoolean textEmitted = new AtomicBoolean();
  private final AtomicInteger turn = new AtomicInteger(1);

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
