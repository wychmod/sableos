package com.sableos.core.run;

/** 单次非交互运行的确定性退出码。 */
public enum SingleRunExitCode {
  COMPLETED(0),
  FAILED(1),
  INPUT_ERROR(2),
  TIMED_OUT(124),
  CANCELLED(130);

  private final int code;

  SingleRunExitCode(int code) {
    this.code = code;
  }

  /** 进程退出码。 */
  public int code() {
    return code;
  }

  /**
   * 从运行终态派生退出码；未受理或未知状态按失败处理。
   *
   * @param status 最终运行状态
   * @return 对应退出码
   */
  public static SingleRunExitCode fromStatus(RunStatus status) {
    if (status == null) {
      return FAILED;
    }
    return switch (status) {
      case COMPLETED -> COMPLETED;
      case FAILED -> FAILED;
      case TIMED_OUT -> TIMED_OUT;
      case CANCELLED -> CANCELLED;
      default -> FAILED;
    };
  }
}
