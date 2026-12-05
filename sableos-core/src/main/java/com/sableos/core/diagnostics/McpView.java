package com.sableos.core.diagnostics;

import com.sableos.core.mcp.CredentialStatus;
import com.sableos.core.mcp.McpServerSource;
import com.sableos.core.mcp.McpTransportType;
import java.time.Instant;

/**
 * 与当前 Agent 相关的 MCP 服务只读投影（031）。
 *
 * <p>状态、时间与版本直接来自 028 {@code McpStatusSnapshot}；无快照时未获得的观察字段保持 {@code null}。
 *
 * @param name 服务名
 * @param transport 传输类型
 * @param source 配置来源
 * @param status 依赖状态
 * @param credentialStatus 凭据配置态
 * @param loadedToolCount 快照报告的工具数；无快照为 {@code null}
 * @param lastCheckedAt 最近检查时间
 * @param configVersion 观测版本号
 * @param stale 观测是否已超过阈值；无时间戳为 {@code null}
 * @param issueCode 固定问题码
 * @param summary 固定中文摘要
 */
public record McpView(
    String name,
    McpTransportType transport,
    McpServerSource source,
    DependencyStatus status,
    CredentialStatus credentialStatus,
    Integer loadedToolCount,
    Instant lastCheckedAt,
    Long configVersion,
    Boolean stale,
    String issueCode,
    String summary) {}
