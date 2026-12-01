package com.sableos.tool;

/**
 * {@code @Tool} 方法用来表达「这是一次失败结果」的信号。
 *
 * <p>注解方法的返回值只能表示成功；Spring AI 会把抛出的异常包成 {@code ToolExecutionException}，{@code AnnotatedToolAdapter}
 * 认出本类型后还原成 {@code ToolResult.failure}，并保留 {@link #isRetryable()}。其它异常仍按原口径上抛，由 ToolExecutor
 * 包成可重试失败。
 */
public final class ToolFailureException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final boolean retryable;

  public ToolFailureException(String message, boolean retryable) {
    super(message);
    this.retryable = retryable;
  }

  public ToolFailureException(String message, boolean retryable, Throwable cause) {
    super(message, cause);
    this.retryable = retryable;
  }

  public boolean isRetryable() {
    return retryable;
  }
}
