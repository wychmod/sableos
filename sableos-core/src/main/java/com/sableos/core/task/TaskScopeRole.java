package com.sableos.core.task;

/** 主体在一个协作范围内的角色（024）。权限由低到高：{@link #VIEWER} &lt; {@link #MEMBER} &lt; {@link #LEAD}。 */
public enum TaskScopeRole {
  /** 只读：查看任务与对账视图。 */
  VIEWER,
  /** 成员：查看 + 领取未分配或指派给自己的任务 + 更新自己负责的任务。 */
  MEMBER,
  /** 负责人：成员全部权限 + 创建、分派 / 改派、调整依赖、取消。 */
  LEAD;

  /** 判定 {@code required} 动作所需的最低角色是否被本角色覆盖。 */
  public boolean covers(TaskScopeRole required) {
    return required != null && ordinal() >= required.ordinal();
  }
}
