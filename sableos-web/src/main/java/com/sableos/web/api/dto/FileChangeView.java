package com.sableos.web.api.dto;

import java.time.Instant;

/**
 * 单条文件变更记录的响应视图（025）。
 *
 * @param changeId 变更标识
 * @param runId 运行标识
 * @param sessionId 会话标识
 * @param workspaceId 任务工作区标识
 * @param toolCallId 关联工具调用
 * @param toolName 工具名
 * @param operationType 操作类型
 * @param attribution 变更归属
 * @param changeSeq 运行内单调序号
 * @param requestedPath 工具原始路径（已净化控制字符）
 * @param resolvedRealPath 规范真实路径
 * @param preVersionHash 写前版本哈希（新建前为 {@code ABSENT}）
 * @param postVersionHash 写后版本哈希（删除后为 {@code ABSENT}）
 * @param diffSha256 变更指纹
 * @param diffPreview 有界脱敏 diff 预览
 * @param approvalInteractionId 关联 022 审批请求
 * @param snapshotArtifactId 关联 034 产物
 * @param protectionLevel 实际达成的保护级别
 * @param rollbackStatus 回退状态
 * @param rollbackConflictReason 冲突原因
 * @param rollbackActualHash 冲突时的实盘哈希
 * @param rolledBackBy 回退操作者
 * @param rolledBackAt 回退时间
 * @param traceId 链路标识
 * @param createdAt 记录时间
 */
public record FileChangeView(
    String changeId,
    String runId,
    String sessionId,
    String workspaceId,
    String toolCallId,
    String toolName,
    String operationType,
    String attribution,
    int changeSeq,
    String requestedPath,
    String resolvedRealPath,
    String preVersionHash,
    String postVersionHash,
    String diffSha256,
    String diffPreview,
    String approvalInteractionId,
    String snapshotArtifactId,
    String protectionLevel,
    String rollbackStatus,
    String rollbackConflictReason,
    String rollbackActualHash,
    String rolledBackBy,
    Instant rolledBackAt,
    String traceId,
    Instant createdAt) {}
