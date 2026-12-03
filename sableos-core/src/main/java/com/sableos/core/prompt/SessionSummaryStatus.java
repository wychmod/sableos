package com.sableos.core.prompt;

/** 会话摘要状态（契约 §4.1、data-model §4.2）。 */
public enum SessionSummaryStatus {

  /** 当前生效；同会话任意时刻至多一条。 */
  ACTIVE,

  /** 已被更高版本的新 ACTIVE 摘要取代。 */
  SUPERSEDED,

  /** 重启或读取时检测到 historyVersion / coveredDigest 不一致，判定过期。 */
  INVALIDATED,

  /** 摘要调用失败 / 超时 / 空响应；不覆盖既有 ACTIVE。 */
  FAILED
}
