package com.sableos.core.memory;

/**
 * 提交前确证后端不可达（027 → HTTP 503）：候选状态已安全回退 {@code PENDING} / {@code FAILED_RETRYABLE}，调用方可安全重试。
 *
 * <p>message 为固定话术，不回显后端异常细节。
 */
public class MemoryBackendUnavailableException extends RuntimeException {

  public MemoryBackendUnavailableException(String message, Throwable cause) {
    super(message, cause);
  }
}
