package com.sableos.web.api;

import com.sableos.core.filechange.CreateTaskWorkspaceCommand;
import com.sableos.core.filechange.TaskWorkspace;
import com.sableos.core.filechange.TaskWorkspaceService;
import com.sableos.core.filechange.TaskWorkspaceType;
import com.sableos.core.filechange.WorkspaceCleanupResult;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalContext;
import com.sableos.web.api.dto.CreateTaskWorkspaceRequest;
import com.sableos.web.api.dto.TaskWorkspaceView;
import com.sableos.web.api.dto.WorkspaceCleanupView;
import com.sableos.web.common.ApiResponse;
import com.sableos.web.error.ResourceNotFoundException;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 任务隔离工作区的创建、查询与安全清理（025）。
 *
 * <p>鉴权由 {@link TaskWorkspaceService} 内部按 {@code ownerPrincipalId} 判定；不存在返回 404，清理被阻断返回 409 并带上明细。
 */
@RestController
@RequestMapping("/api/v1/workspaces/tasks/{workspaceId}")
@SuppressFBWarnings(
    value = {"SPRING_ENDPOINT", "EI_EXPOSE_REP2"},
    justification =
        "这些端点由 TaskWorkspaceService 内部按 ownerPrincipalId 判定归属，未认证 401、越权 403。"
            + "注入的 TaskWorkspaceService 与 AccessAuthorizer 是协作者，本类不把它们返回给调用方。")
public class TaskWorkspaceApiController {

  private final TaskWorkspaceService workspaceService;
  private final AccessAuthorizer accessAuthorizer;

  public TaskWorkspaceApiController(
      TaskWorkspaceService workspaceService, AccessAuthorizer accessAuthorizer) {
    this.workspaceService = workspaceService;
    this.accessAuthorizer = accessAuthorizer;
  }

  /** 创建或幂等绑定任务隔离工作区；标识冲突返回 409。 */
  @PostMapping
  public ApiResponse<TaskWorkspaceView> create(
      @PathVariable String workspaceId,
      @RequestBody(required = false) CreateTaskWorkspaceRequest request) {
    Principal principal = accessAuthorizer.requireAuthenticated(PrincipalContext.currentOrNull());
    CreateTaskWorkspaceRequest body =
        request == null
            ? new CreateTaskWorkspaceRequest(null, null, null, null, null, null)
            : request;
    TaskWorkspace workspace =
        workspaceService.createOrBind(
            new CreateTaskWorkspaceCommand(
                workspaceId,
                body.workOrderId(),
                body.runId(),
                body.sessionId(),
                parseType(body.type()),
                body.sourceRepoPath(),
                body.baseRef()),
            principal);
    return ApiResponse.ok(toView(workspace));
  }

  /** 查询工作区；不存在返回 404。 */
  @GetMapping
  public ApiResponse<TaskWorkspaceView> get(@PathVariable String workspaceId) {
    Principal principal = accessAuthorizer.requireAuthenticated(PrincipalContext.currentOrNull());
    TaskWorkspace workspace =
        workspaceService
            .get(workspaceId, principal)
            .orElseThrow(() -> new ResourceNotFoundException("任务工作区不存在"));
    return ApiResponse.ok(toView(workspace));
  }

  /** 安全清理。存在其他活动引用时即使 {@code force=true} 也 409；存在未提交改动且 {@code force=false} 时 409 并返回脏文件清单。 */
  @DeleteMapping
  public ApiResponse<WorkspaceCleanupView> cleanup(
      @PathVariable String workspaceId,
      @RequestParam(name = "force", defaultValue = "false") boolean force) {
    Principal principal = accessAuthorizer.requireAuthenticated(PrincipalContext.currentOrNull());
    workspaceService
        .get(workspaceId, principal)
        .orElseThrow(() -> new ResourceNotFoundException("任务工作区不存在"));
    WorkspaceCleanupResult result = workspaceService.cleanup(workspaceId, force, principal);
    return ApiResponse.ok(toCleanupView(result));
  }

  private static TaskWorkspaceType parseType(String raw) {
    if (raw == null || raw.isBlank()) {
      return TaskWorkspaceType.DIRECTORY;
    }
    try {
      return TaskWorkspaceType.valueOf(raw);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("type 只接受 DIRECTORY 或 GIT_WORKTREE");
    }
  }

  private static TaskWorkspaceView toView(TaskWorkspace workspace) {
    return new TaskWorkspaceView(
        workspace.workspaceId(),
        workspace.workOrderId(),
        workspace.runId(),
        workspace.sessionId(),
        workspace.ownerPrincipalId(),
        workspace.type().name(),
        workspace.rootPath().toString(),
        workspace.sourceRepoPath() == null ? null : workspace.sourceRepoPath().toString(),
        workspace.baseRef(),
        workspace.branchName(),
        workspace.status().name(),
        workspace.cleanupReason(),
        workspace.cleanedBy(),
        workspace.createdAt(),
        workspace.updatedAt(),
        workspace.cleanedAt());
  }

  private static WorkspaceCleanupView toCleanupView(WorkspaceCleanupResult result) {
    return new WorkspaceCleanupView(
        result.workspaceId(),
        result.status().name(),
        result.cleaned(),
        result.activeReferenceIds(),
        result.uncommittedFiles(),
        result.unmergedCommitCount(),
        result.detail());
  }
}
