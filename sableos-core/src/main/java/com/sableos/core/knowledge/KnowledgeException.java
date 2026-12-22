package com.sableos.core.knowledge;

import java.io.Serial;

/** 知识库领域异常：调用方可按 {@link #code()} 给出稳定响应，不解析异常消息。 */
public final class KnowledgeException extends RuntimeException {

  @Serial private static final long serialVersionUID = 1L;

  private final KnowledgeErrorCode code;
  private final boolean retryable;

  public KnowledgeException(KnowledgeErrorCode code, String message) {
    this(code, message, false, null);
  }

  public KnowledgeException(KnowledgeErrorCode code, String message, boolean retryable) {
    this(code, message, retryable, null);
  }

  public KnowledgeException(
      KnowledgeErrorCode code, String message, boolean retryable, Throwable cause) {
    super(message, cause);
    if (code == null) {
      throw new IllegalArgumentException("code 不能为空");
    }
    this.code = code;
    this.retryable = retryable;
  }

  public KnowledgeErrorCode code() {
    return code;
  }

  public boolean retryable() {
    return retryable;
  }
}
