package com.sableos.core.hook;

/** 生命周期 Hook 的触发节点（FR-001）。 */
public enum HookPoint {
  /** 工具实际执行前的阻断性决策点。 */
  PRE_TOOL,
  /** 工具执行并落审计后的观察性扩展点。 */
  POST_TOOL,
  /** 运行唯一终态确定并发布后的观察性扩展点。 */
  RUN_END
}
