package com.sableos.core.task;

/** 对共享任务范围的一次对象级授权动作（024）。 */
public enum TaskAction {
  /** 查看任务详情与列表。 */
  VIEW,
  /** 在范围内创建任务。 */
  CREATE,
  /** 分派或改派负责人。 */
  ASSIGN,
  /** 领取任务。 */
  CLAIM,
  /** 更新自己负责的任务状态、进展或阻塞原因。 */
  UPDATE,
  /** 调整任务的前置依赖集合。 */
  ADJUST_DEPENDENCIES,
  /** 取消任务（进入 {@code CANCELLED} 终态）。 */
  CANCEL,
  /** 读取范围对账视图。 */
  RECONCILE
}
