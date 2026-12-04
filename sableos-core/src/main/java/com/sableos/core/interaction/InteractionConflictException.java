package com.sableos.core.interaction;

/** 交互请求状态冲突（不同决定、已过期、已取消）-> Web 409。 */
public final class InteractionConflictException extends RuntimeException {

  private final String requestId;
  private final InteractionStatus currentStatus;
  private final String conflictCode;

  public InteractionConflictException(
      String requestId, InteractionStatus currentStatus, String conflictCode, String message) {
    super(message);
    this.requestId = requestId;
    this.currentStatus = currentStatus;
    this.conflictCode = conflictCode;
  }

  public String requestId() {
    return requestId;
  }

  public InteractionStatus currentStatus() {
    return currentStatus;
  }

  public String conflictCode() {
    return conflictCode;
  }
}
