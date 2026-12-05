package com.sableos.core.filechange;

import java.nio.file.Path;
import java.time.Instant;

/**
 * 任务隔离工作区（025 / FR-006）。
 *
 * @param workspaceId 安全目录段 {@code [A-Za-z0-9][A-Za-z0-9_.-]{0,63}}
 * @param workOrderId 关联 023 工单，可为空
 * @param runId 关联 018 运行，可为空
 * @param sessionId 关联会话，可为空
 * @param ownerPrincipalId 创建并拥有该工作区的可信主体 ID
 * @param type 工作区类型
 * @param rootPath 规范真实路径（{@code ACTIVE} 状态在表内唯一）
 * @param sourceRepoPath {@code GIT_WORKTREE} 时的源仓库路径
 * @param baseRef {@code GIT_WORKTREE} 基线分支 / 提交
 * @param branchName {@code GIT_WORKTREE} 独立分支名
 * @param status 状态
 * @param cleanupReason 清理原因审计
 * @param cleanedBy 执行清理的主体
 * @param createdAt 创建时间
 * @param updatedAt 更新时间
 * @param cleanedAt 清理完成时间
 */
public record TaskWorkspace(
    String workspaceId,
    String workOrderId,
    String runId,
    String sessionId,
    String ownerPrincipalId,
    TaskWorkspaceType type,
    Path rootPath,
    Path sourceRepoPath,
    String baseRef,
    String branchName,
    TaskWorkspaceStatus status,
    String cleanupReason,
    String cleanedBy,
    Instant createdAt,
    Instant updatedAt,
    Instant cleanedAt) {}
