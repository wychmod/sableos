package com.sableos.core.mcp;

/**
 * MCP 服务连接状态（028）。
 *
 * <p>精确对齐 031 配置诊断的 {@code DependencyStatus} 口径，供其直接复用，避免状态枚举分裂。
 */
public enum McpServerStatus {
  /** 连接可用、工具已加载。 */
  AVAILABLE,
  /** 超时 / 连接失败 / TLS / 认证失败 / 沙箱拒绝 / 传输错误。 */
  UNREACHABLE,
  /** 凭据引用缺失或配置不完整，未发起外部请求。 */
  UNCONFIGURED,
  /** 已配置但尚未检查（{@code connectNow=false} 或禁用）。 */
  UNCHECKED
}
