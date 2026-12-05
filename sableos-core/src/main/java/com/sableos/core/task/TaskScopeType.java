package com.sableos.core.task;

/** 共享任务的协作范围类型（024）。 */
public enum TaskScopeType {
  /** 范围是 023 的一张工单，成员由工单归属继承。 */
  WORK_ORDER,
  /** 范围是独立团队，与工单无关。 */
  TEAM
}
