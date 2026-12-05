package com.sableos.core.filechange;

/**
 * 创建 / 绑定任务工作区命令（025）。
 *
 * @param workspaceId 安全目录段 {@code [A-Za-z0-9][A-Za-z0-9_.-]{0,63}}
 * @param workOrderId 关联 023 工单，可为空
 * @param runId 关联 018 运行，可为空
 * @param sessionId 关联会话，可为空
 * @param requestedType {@code DIRECTORY} 或 {@code GIT_WORKTREE}（需配置启用且源仓库合法）
 * @param sourceRepoPath {@code GIT_WORKTREE} 时必填
 * @param baseRef {@code GIT_WORKTREE} 时可选，默认 {@code HEAD}
 */
public record CreateTaskWorkspaceCommand(
    String workspaceId,
    String workOrderId,
    String runId,
    String sessionId,
    TaskWorkspaceType requestedType,
    String sourceRepoPath,
    String baseRef) {}
