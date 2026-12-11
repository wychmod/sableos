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
  /**
   * 041：本轮已组装好提示词、正等待模型返回。非终态，负载只有 {@code turn}。
   *
   * <p>放在 {@link #RUN_TERMINAL} 之前保持「终态最后」的可读顺序；新增枚举值向后兼容——018 契约要求消费方跳过未知非终态类型，既有消费方
   * 不受影响。事件只在真正发起模型调用前发出，上下文超预算（零调用）时零发布。
   */
  MODEL_REQUESTED,
  RUN_TERMINAL;

  /** 是否为一次运行的唯一终态事件。 */
  public boolean isTerminal() {
    return this == RUN_TERMINAL;
  }
}
