package com.sableos.core.interaction;

/** 会话当前有 WAITING_INPUT 运行占用时抛出的忙碌异常（Web -> 409，CLI -> 提示并保留 REPL）。 */
public final class SessionBusyException extends RuntimeException {

  private final String sessionId;
  private final String waitingRunId;
  private final String waitingRequestId;

  public SessionBusyException(String sessionId, String waitingRunId, String waitingRequestId) {
    super("会话正在等待交互响应，暂不可发送新消息（runId=" + waitingRunId + ", requestId=" + waitingRequestId + "）");
    this.sessionId = sessionId;
    this.waitingRunId = waitingRunId;
    this.waitingRequestId = waitingRequestId;
  }

  public String sessionId() {
    return sessionId;
  }

  public String waitingRunId() {
    return waitingRunId;
  }

  public String waitingRequestId() {
    return waitingRequestId;
  }
}
