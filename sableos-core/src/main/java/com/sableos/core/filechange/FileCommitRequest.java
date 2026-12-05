package com.sableos.core.filechange;

import java.nio.file.Path;
import java.util.function.Function;

/**
 * 一次受保护提交请求（025）。
 *
 * @param runId 运行标识；无活动运行时由独立上下文生成或回退 {@code standalone}
 * @param sessionId 会话标识（版本追踪严格按会话隔离）
 * @param workspaceId 活动任务工作区标识，可为空
 * @param toolCallId 关联 {@code tool_invocations.tool_call_id}，可为空
 * @param toolName 发起工具名（{@code write_file} / {@code edit_file} / {@code multi_edit} / 回退）
 * @param operationType 操作类型
 * @param requestedPath 工具调用传入的原始路径
 * @param versionCheckMode 版本校验模式
 * @param expectedVersion {@link VersionCheckMode#REQUIRE_VERSION_MATCH} 时必填，其他模式可空
 * @param approvalBinding 022 审批触发时必填；未启审批为 {@code null}
 * @param deleteTarget {@code true} 仅用于 {@link FileOperationType#ROLLBACK_DELETE}
 * @param contentTransformer 锁内执行的内容变换（入参为锁内读到的当前全文，返回新全文）；删除时为 {@code null}
 */
public record FileCommitRequest(
    String runId,
    String sessionId,
    String workspaceId,
    String toolCallId,
    String toolName,
    FileOperationType operationType,
    Path requestedPath,
    VersionCheckMode versionCheckMode,
    FileVersion expectedVersion,
    ApprovalBinding approvalBinding,
    boolean deleteTarget,
    Function<String, ContentTransformResult> contentTransformer) {}
