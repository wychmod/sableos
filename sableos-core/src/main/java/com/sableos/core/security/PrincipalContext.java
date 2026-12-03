package com.sableos.core.security;

/**
 * 当前线程的可信主体。
 *
 * <p>普通 {@code ThreadLocal}，禁止 {@code InheritableThreadLocal}。跨线程必须用 {@code RuntimeContextSnapshot}
 * 显式传播。
 */
public final class PrincipalContext {

  private static final ThreadLocal<Principal> CURRENT = new ThreadLocal<>();

  private PrincipalContext() {}

  /** 当前主体；没有上下文时返回匿名，而不是 null。 */
  public static Principal current() {
    Principal principal = CURRENT.get();
    return principal == null ? Principal.ANONYMOUS : principal;
  }

  /** 供快照捕获：没有上下文时返回 null，便于原样恢复。 */
  public static Principal currentOrNull() {
    return CURRENT.get();
  }

  /** 安装主体并在关闭时恢复原值。 */
  public static Scope open(Principal principal) {
    Principal previous = CURRENT.get();
    if (principal == null) {
      CURRENT.remove();
    } else {
      CURRENT.set(principal);
    }
    return new Scope(previous);
  }

  /** 清掉当前线程的主体。 */
  public static void clear() {
    CURRENT.remove();
  }

  /** 主体作用域。 */
  public static final class Scope implements AutoCloseable {

    private final Principal previous;

    private Scope(Principal previous) {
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
