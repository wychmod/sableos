package com.sableos.core.mcp;

import java.time.Instant;
import java.util.List;

/**
 * 分服务运行态只读快照（028）：028 状态 API 与 031 配置诊断的唯一权威数据结构。
 *
 * <p><b>严禁</b>包含任何原始凭据值、完整异常堆栈或未净化 URL query。
 *
 * @param serverName 服务名
 * @param transport 传输类型
 * @param enabled 是否启用
 * @param source 配置来源
 * @param endpointSummary 安全摘要（stdio 仅可执行文件 basename；HTTP 仅 {@code scheme://host[:port]/path}）
 * @param credentialStatus 凭据态
 * @param credentialRef 凭据引用名（严禁明文）
 * @param status 连接状态
 * @param loadedToolCount 当前可用工具数
 * @param loadedToolNames 当前可用工具名
 * @param failureSummary 脱敏截断后的可诊断摘要
 * @param lastCheckedAt 最近检查时间
 * @param configVersion 单调递增观测版本号
 */
public record McpStatusSnapshot(
    String serverName,
    McpTransportType transport,
    boolean enabled,
    McpServerSource source,
    String endpointSummary,
    CredentialStatus credentialStatus,
    String credentialRef,
    McpServerStatus status,
    int loadedToolCount,
    List<String> loadedToolNames,
    String failureSummary,
    Instant lastCheckedAt,
    long configVersion) {

  public McpStatusSnapshot {
    loadedToolNames = (loadedToolNames == null) ? List.of() : List.copyOf(loadedToolNames);
  }
}
