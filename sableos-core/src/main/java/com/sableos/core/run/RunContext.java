package com.sableos.core.run;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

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
