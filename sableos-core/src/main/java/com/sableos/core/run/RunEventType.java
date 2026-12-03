package com.sableos.core.run;

/** 运行事件类型。未知的非终态类型由消费方跳过，终态只有 {@link #RUN_TERMINAL}。 */
public enum RunEventType {
  RUN_ACCEPTED,
  TEXT_DELTA,
  TOOL_STARTED,
  TOOL_FINISHED,
  RUN_WAITING,
  RUN_RESUMED,
  RECOVERY_STAGE,
  RUN_TERMINAL;

  /** 是否为一次运行的唯一终态事件。 */
  public boolean isTerminal() {
    return this == RUN_TERMINAL;
  }
}
