package com.sableos.core.hook;

/** 首版有明确契约的 Hook 动作类型（research D-02）。 */
public enum HookActionType {
  /** 纯内存声明式校验，仅允许绑定 {@link HookPoint#PRE_TOOL}。 */
  RULE_VALIDATE,
  /** 结构化净化日志记录，三个节点均可用。 */
  AUDIT_LOG,
  /** 按名引用全局通知渠道外发，仅允许绑定后置节点。 */
  NOTIFY_CHANNEL
}
