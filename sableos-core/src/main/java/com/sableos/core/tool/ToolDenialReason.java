package com.sableos.core.tool;

/** 执行期工具拒绝原因（021）：固定判定顺序下的精确原因码，落审计与错误消息。 */
public enum ToolDenialReason {
  /** 注册表不存在该工具。 */
  UNKNOWN_TOOL,
  /** 当前 Profile 未声明该工具。 */
  PROFILE_NOT_DECLARED,
  /** 本次运行授权不包含该工具。 */
  RUN_GRANT_DENIED,
  /** 运行期已被显式撤销。 */
  TOOL_REVOKED,
  /** 工具当前被禁用或依赖服务不可用。 */
  TOOL_UNAVAILABLE
}
