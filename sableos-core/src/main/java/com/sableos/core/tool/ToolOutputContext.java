package com.sableos.core.tool;

/**
 * 当前工具调用的增量输出上下文（045）。
 *
 * <p>{@code shell} 这类长命令工具要在执行过程中把输出推给 018 运行事件，而它的 {@code @Tool} 方法签名只有入参—— 与 30 节 {@code
 * ToolExecutionContext} 同一问题。{@code ToolExecutor} 在执行前安装、执行后恢复原值，因此「没有运行 上下文时零发布」是一条天然判据，不需要工具自己判断。
 *
 * <p><b>普通 {@code ThreadLocal}，严禁 {@code InheritableThreadLocal}</b>（AGENTS §5.2）：排空线程由 {@code
 * shell()} 创建、pump 作为参数显式传进去，不靠线程继承传递。
 */
public final class ToolOutputContext {

  private static final ThreadLocal<ToolOutputPublisher> CURRENT = new ThreadLocal<>();

  private ToolOutputContext() {}

  /** 当前线程的发布口；无运行事件口（单测直调、非运行入口）时为 {@code null}。 */
  public static ToolOutputPublisher current() {
    return CURRENT.get();
  }

  /** 安装到当前线程；关闭时恢复目标线程原来的值（不是清空）。 */
  public static Scope open(ToolOutputPublisher publisher) {
    ToolOutputPublisher previous = CURRENT.get();
    if (publisher == null) {
      CURRENT.remove();
    } else {
      CURRENT.set(publisher);
    }
    return new ScopeImpl(previous);
  }

  /** 清除当前线程的发布口。 */
  public static void clear() {
    CURRENT.remove();
  }

  /** 一次安装的作用域。 */
  public interface Scope extends AutoCloseable {
    @Override
    void close();
  }

  private static final class ScopeImpl implements Scope {

    private final ToolOutputPublisher previous;

    private ScopeImpl(ToolOutputPublisher previous) {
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
