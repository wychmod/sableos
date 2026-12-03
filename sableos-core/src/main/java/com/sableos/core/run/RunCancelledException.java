package com.sableos.core.run;

/** 调用方主动取消。由协调器收敛成 {@link RunStatus#CANCELLED}。 */
public final class RunCancelledException extends RuntimeException {

  public RunCancelledException(String message) {
    super(message);
  }
}
