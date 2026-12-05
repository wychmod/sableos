package com.sableos.web.api.dto;

import java.time.Instant;

/**
 * 任务隔离工作区响应视图（025）。
 *
 * @param workspaceId 工作区标识
 * @param workOrderId 关联 023 工单
 * @param runId 关联 018 运行
 * @param sessionId 关联会话
 * @param ownerPrincipalId 创建者主体 ID
 * @param type 工作区类型
 * @param rootPath 规范真实路径
 * @param sourceRepoPath Git worktree 源仓库路径
 * @param baseRef 基线分支 / 提交
 * @param branchName 独立分支名
 * @param status 状态
 * @param cleanupReason 清理原因
 * @param cleanedBy 执行清理的主体
 * @param createdAt 创建时间
 * @param updatedAt 更新时间
 * @param cleanedAt 清理完成时间
 */
public record TaskWorkspaceView(
    String workspaceId,
    String workOrderId,
    String runId,
    String sessionId,
    String ownerPrincipalId,
    String type,
    String rootPath,
    String sourceRepoPath,
    String baseRef,
    String branchName,
    String status,
    String cleanupReason,
    String cleanedBy,
    Instant createdAt,
    Instant updatedAt,
    Instant cleanedAt) {}
