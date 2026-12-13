package com.sableos.core.run;

/**
 * 子任务（委派工单）的完成情况（056）。
 *
 * <p>023 的 {@code delegate_task} 是<b>同步工单</b>：{@code DefaultDelegationServiceImpl} 在父运行返回前阻塞等待
 * {@code awaitChild}，父运行收敛时该工单必然已终态。因此「父运行完成但仍有排队工单」在本版本不可构造， v2 以 {@link #NOT_APPLICABLE} 显式输出，不伪造
 * {@code relatedTaskIds}，也不新增工单查询装配。
 *
 * <p>把结论做成枚举而不是省略字段，是为了让脚本能区分「本版本不适用」与「查询失败」——后者留待未来异步工单支持时再引入。
 */
public enum SingleRunSubtaskState {

  /** 本版本的委派是同步语义，不存在「父运行完成但子任务仍在排队」的状态。 */
  NOT_APPLICABLE
}
