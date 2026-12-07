package com.sableos.core.artifact;

/**
 * 清理执行器暂不可用（034 / 契约 §3：队列容量不足返回 {@code 503}）。
 *
 * <p>受理时执行器已饱和或停机：批次被撤销、幂等键不被预留，客户端可用同一键立即重试。
 */
public class ArtifactQueueUnavailableException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  public ArtifactQueueUnavailableException(String message, Throwable cause) {
    super(message, cause);
  }
}
