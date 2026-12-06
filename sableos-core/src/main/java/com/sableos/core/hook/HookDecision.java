package com.sableos.core.hook;

/** 前置 Hook 的唯一合法决定：只可维持或进一步拒绝，绝不扩大权限（FR-002）。 */
public enum HookDecision {
  /** 明确允许继续（不赋予任何新权限）。 */
  ALLOW,
  /** 明确拒绝。 */
  DENY
}
