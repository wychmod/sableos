package com.sableos.core.interaction;

/** 决定生效后调度一次异步恢复。实现位于装配层，负责跨线程打开运行上下文。 */
public interface InteractionResumeScheduler {

  /**
   * 调度恢复。
   *
   * @param runId 运行标识
   * @param requestId 已决定的交互请求
   * @param suspendedStateJson 恢复快照（在清空运行等待列之前捕获）
   */
  void schedule(String runId, String requestId, String suspendedStateJson);
}
