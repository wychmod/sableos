package com.sableos.core.prompt;

/**
 * 上下文取舍诊断的按需开关（047）。
 *
 * <p><b>默认关闭</b>：正常路径不记录任何东西，零额外开销；只有显式请求诊断的一次构建才收集明细。开关随当前线程传递（普通 {@link
 * ThreadLocal}，作用域关闭时恢复原值），不用 {@code InheritableThreadLocal}、不新增 {@code TaskDecorator}。
 *
 * <p>之所以做成「按需拉取」而不是「每次都记」：诊断要在同一次运行里覆盖三种情形（工具原文保留 / 工具结果改用引用 / 较早历史整组跳过）， 而 ReAct
 * 循环每轮都组装一次上下文——若默认开启，长运行会持续累积明细。按需模式让调用方（诊断端点 / 验收测试）自己决定 为哪一次请求付这份成本。
 */
public final class ContextDiagnosticsContext {

  private static final ThreadLocal<Boolean> ENABLED = new ThreadLocal<>();

  private ContextDiagnosticsContext() {}

  /** 当前线程是否处于「收集上下文诊断」的作用域内。 */
  public static boolean enabled() {
    return Boolean.TRUE.equals(ENABLED.get());
  }

  /** 打开诊断收集；关闭时恢复原值（不是清空，避免嵌套作用域互相抹除）。 */
  public static Scope open() {
    Boolean previous = ENABLED.get();
    ENABLED.set(Boolean.TRUE);
    return new Scope(previous);
  }

  /** 诊断收集作用域。 */
  public static final class Scope implements AutoCloseable {

    private final Boolean previous;

    private Scope(Boolean previous) {
      this.previous = previous;
    }

    @Override
    public void close() {
      if (previous == null) {
        ENABLED.remove();
      } else {
        ENABLED.set(previous);
      }
    }
  }
}
