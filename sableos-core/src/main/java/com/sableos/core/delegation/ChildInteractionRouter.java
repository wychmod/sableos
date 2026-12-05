package com.sableos.core.delegation;

/** 023 与 022 的衔接端口：子运行提问 / 审批在父会话呈现，决定绑定实际请求的子运行。 */
public interface ChildInteractionRouter {

  /**
   * 子运行是否具备可验证的交互人（源自父运行交互能力与 {@code delegation.allow_interaction}）。
   *
   * <p>定时任务 / 无交互同步入口恒返回 false：子运行内触发提问时走 022 无人值守快速失败，零等待行。
   */
  boolean isInteractiveSupported(String childRunId);

  /**
   * 同步子运行进入 022 WAITING_INPUT 时调用：工单置 WAITING_INPUT，父运行同步进入关联等待（预算暂停）。
   *
   * @param childRunId 子运行
   * @param interactionRequestId 022 交互请求标识
   */
  void onChildWaiting(String childRunId, String interactionRequestId);

  /**
   * 授权主体完成对子运行的合法答复 / 审批后调用：工单回到 RUNNING，父运行按原剩余预算恢复（不重置）。
   *
   * @param childRunId 子运行
   * @param interactionRequestId 022 交互请求标识
   */
  void onChildResumed(String childRunId, String interactionRequestId);
}
