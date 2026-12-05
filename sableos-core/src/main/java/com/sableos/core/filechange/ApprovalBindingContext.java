package com.sableos.core.filechange;

/**
 * 已批准的 022 文件绑定线程上下文（025）。
 *
 * <p>022 的执行前复核发生在 {@code ToolExecutor}，而真正的写盘发生在 {@code FileTools} → {@code
 * ProtectedFileCommitter} 的临界区里。两者之间存在时间窗：只靠执行前复核，文件可能在复核后被改。
 * 本上下文把<b>已批准的三元组</b>带进临界区，由提交器在锁内按最新实盘重算后逐项比对。
 *
 * <p><b>普通 {@code ThreadLocal}，严禁 {@code InheritableThreadLocal}</b>（AGENTS.md §5.2）。文件工具是 {@code
 * WRITE} 类，021 只并行派发已验证的只读调用，因此审批链路不跨线程。
 */
public final class ApprovalBindingContext {

  private static final ThreadLocal<ApprovalBinding> CURRENT = new ThreadLocal<>();

  private ApprovalBindingContext() {}

  /** 当前线程已批准的绑定；未走审批时为 {@code null}。 */
  public static ApprovalBinding current() {
    return CURRENT.get();
  }

  /** 安装到当前线程；关闭时恢复目标线程原来的值（不是清空）。 */
  public static Scope open(ApprovalBinding binding) {
    ApprovalBinding previous = CURRENT.get();
    if (binding == null) {
      CURRENT.remove();
    } else {
      CURRENT.set(binding);
    }
    return new ScopeImpl(previous);
  }

  /** 清除当前线程的绑定。 */
  public static void clear() {
    CURRENT.remove();
  }

  /** 一次安装的作用域。 */
  public interface Scope extends AutoCloseable {
    @Override
    void close();
  }

  private static final class ScopeImpl implements Scope {

    private final ApprovalBinding previous;

    private ScopeImpl(ApprovalBinding previous) {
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
