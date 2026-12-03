package com.sableos.core.run;

/** 超过受理时固化的截止时间。由协调器收敛成 {@link RunStatus#TIMED_OUT}。 */
public final class RunTimedOutException extends RuntimeException {

  public RunTimedOutException(String message) {
    super(message);
  }
}
