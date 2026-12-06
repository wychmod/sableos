package com.sableos.core.preflight;

/**
 * 试跑运行期间的安全观察口：工具执行路径把「计划渠道」与「拟发送正文」写进本次运行的报告。
 *
 * <p>普通 {@code ThreadLocal}，随运行线程安装与关闭；跨线程仍走 {@code RuntimeContextSnapshot}。这里只承载已经判定为试跑的动作，
 * 不改变任何执行结论。
 */
public final class PreflightRuntime {

  /** 报告观察口。 */
  public interface Sink {

    /** 记录一次计划通知渠道（逻辑名与类型，不能是真实地址）。 */
    void plannedChannel(String toolCallId, String channel, String type);

    /** 记录首个有效通知正文（写入方已按契约脱敏并按 UTF-8 截断）。 */
    void preview(PreflightPreview preview);
  }

  private static final ThreadLocal<Sink> CURRENT = new ThreadLocal<>();

  private PreflightRuntime() {}

  /** 当前观察口；没有则返回 null。 */
  public static Sink current() {
    return CURRENT.get();
  }

  /** 安装观察口，关闭时恢复原值。 */
  public static Scope open(Sink sink) {
    Sink previous = CURRENT.get();
    if (sink == null) {
      CURRENT.remove();
    } else {
      CURRENT.set(sink);
    }
    return new Scope(previous);
  }

  /** 观察口作用域。 */
  public static final class Scope implements AutoCloseable {

    private final Sink previous;

    private Scope(Sink previous) {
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
