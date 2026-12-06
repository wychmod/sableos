package com.sableos.core.recovery;

/** 上游缺失可信等待提示时的处理策略。 */
public enum MissingHintStrategy {
  /** 按配置的 defaultWait 做有界等待（仍受 maxWait 与剩余活动预算双重约束）。 */
  BOUNDED_WAIT,
  /** 缺失可信等待提示时直接结束，不等待、不重试。 */
  FAIL_FAST
}
