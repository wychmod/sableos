package com.sableos.web.api.dto;

/**
 * 创建任务隔离工作区请求体（025）。
 *
 * @param workOrderId 关联 023 工单，可为空
 * @param runId 关联 018 运行，可为空
 * @param sessionId 关联会话，可为空
 * @param type {@code DIRECTORY}（默认）或 {@code GIT_WORKTREE}
 * @param sourceRepoPath {@code GIT_WORKTREE} 时必填
 * @param baseRef {@code GIT_WORKTREE} 基线，默认 {@code HEAD}
 */
public record CreateTaskWorkspaceRequest(
    String workOrderId,
    String runId,
    String sessionId,
    String type,
    String sourceRepoPath,
    String baseRef) {}
