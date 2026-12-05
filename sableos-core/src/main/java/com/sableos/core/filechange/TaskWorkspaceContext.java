package com.sableos.core.filechange;

/**
 * 活动任务工作区线程上下文（025）。
 *
 * <p><b>普通 {@code ThreadLocal}，严禁 {@code InheritableThreadLocal}</b>（AGENTS.md §5.2）：跨虚拟线程由 018
 * {@code RuntimeContextSnapshot} 显式捕获、安装并在 {@code finally} 恢复，否则「父线程的任务目录串到子线程」会变成沉默故障。
 */
public final class TaskWorkspaceContext {

  private static final ThreadLocal<TaskWorkspace> CURRENT = new ThreadLocal<>();

  private TaskWorkspaceContext() {}

  /** 当前线程的活动任务工作区；无上下文时为 {@code null}。 */
  public static TaskWorkspace current() {
    return CURRENT.get();
  }

  /** 安装到当前线程；关闭时恢复目标线程原来的值（不是清空）。 */
  public static Scope open(TaskWorkspace workspace) {
    TaskWorkspace previous = CURRENT.get();
    if (workspace == null) {
      CURRENT.remove();
    } else {
      CURRENT.set(workspace);
    }
    return new ScopeImpl(previous);
  }

  /** 清除当前线程的活动任务工作区。 */
  public static void clear() {
    CURRENT.remove();
  }

  /** 一次安装的作用域。 */
  public interface Scope extends AutoCloseable {
    @Override
    void close();
  }

  private static final class ScopeImpl implements Scope {

    private final TaskWorkspace previous;

    private ScopeImpl(TaskWorkspace previous) {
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
