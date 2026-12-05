package com.sableos.core.memory;

/**
 * 候选状态不允许本次操作（027 → HTTP 409）：已拒绝 / 已过期 / 正在并发写入 / 已以不同 scope 批准。
 *
 * <p>message 由服务层按原因码构造，不含调用方输入。
 */
public class MemoryCandidateConflictException extends RuntimeException {

  private final String reasonCode;

  public MemoryCandidateConflictException(String reasonCode, String message) {
    super(message);
    this.reasonCode = reasonCode;
  }

  /** 机器可读的原因码。 */
  public String reasonCode() {
    return reasonCode;
  }
}
