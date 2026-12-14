package com.sableos.core.run;

/**
 * v2 结果里「未完成任务」的信息来源（056）。
 *
 * <p>消费方需要知道 {@code incompleteReasons} 是不是可信：{@link #SESSION_TODOS} 表示已读取会话清单， {@link
 * #NOT_AVAILABLE} 表示本部署没有清单存储或读取失败（<b>不代表已完成</b>）， {@link #NOT_CHECKED} 表示该结果没有任务完成情况的语义（取消 / 超时 /
 * 失败 / 前置拒绝）。
 */
public enum SingleRunTaskSource {

  /** 已按会话读取 024 {@code session_todos}，未完成项已列进 {@code incompleteReasons}。 */
  SESSION_TODOS,

  /** 清单存储未装配或读取抛异常；未完成情况未知，不得解释为「已完成」。 */
  NOT_AVAILABLE,

  /** 该结果不检查任务完成情况（取消、超时、失败、前置拒绝）。 */
  NOT_CHECKED
}
