package com.sableos.core.recovery;

/**
 * 传递当前物理模型尝试的 attemptIndex 与 recoveryAction 至 provider 实现，以便 append-only 写入 llm_calls 审计。
 *
 * <p>内部使用普通 {@link ThreadLocal}（严禁 InheritableThreadLocal），close 时严格恢复调用前原值，支持 019
 * SessionSummarizer 嵌套打开。
 */
public final class ProviderAttemptContext {

  private static final ThreadLocal<AttemptMeta> CURRENT = new ThreadLocal<>();

  private ProviderAttemptContext() {}

  /** 当前物理尝试的元数据。 */
  public record AttemptMeta(int attemptIndex, RecoveryAction recoveryAction) {}

  /** 作用域，关闭时恢复原值。 */
  public interface Scope extends AutoCloseable {
    @Override
    void close();
  }

  /** 无上下文时返回 (1, NONE)。 */
  public static AttemptMeta currentOrDefault() {
    AttemptMeta current = CURRENT.get();
    return current == null ? new AttemptMeta(1, RecoveryAction.NONE) : current;
  }

  /** 安装尝试上下文，关闭时恢复。 */
  public static Scope open(int attemptIndex, RecoveryAction recoveryAction) {
    if (attemptIndex < 1) {
      throw new IllegalArgumentException("attemptIndex 必须从 1 开始");
    }
    AttemptMeta previous = CURRENT.get();
    CURRENT.set(
        new AttemptMeta(
            attemptIndex, recoveryAction == null ? RecoveryAction.NONE : recoveryAction));
    return () -> {
      if (previous == null) {
        CURRENT.remove();
      } else {
        CURRENT.set(previous);
      }
    };
  }
}
