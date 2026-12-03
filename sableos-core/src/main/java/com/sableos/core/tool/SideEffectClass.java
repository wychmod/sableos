package com.sableos.core.tool;

/**
 * 工具副作用类别（021）：并发调度只允许「只读且已声明可并行」的工具重叠执行，其余一律作为串行屏障。
 *
 * <p>未知来源（例如 MCP 工具、自定义插件）默认落 {@link #UNKNOWN}，保守串行——NFR-005 的「默认使用顺序语义」。
 */
public enum SideEffectClass {
  /** 纯只读动作，不修改本地文件、会话状态、长期记忆或远端业务状态。 */
  READ_ONLY,
  /** 修改本地文件、执行外部进程、写会话状态 / 长期记忆、非幂等 HTTP POST 或人工交互。 */
  WRITE,
  /** 对外发送消息 / 告警 / Webhook 通知。 */
  EXTERNAL_NOTIFY,
  /** 未声明、未知来源或外部 MCP 默认类别。 */
  UNKNOWN
}
