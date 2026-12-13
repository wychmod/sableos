package com.sableos.boot.eval;

import com.sableos.core.filechange.CreateTaskWorkspaceCommand;
import com.sableos.core.filechange.TaskWorkspace;
import com.sableos.core.filechange.TaskWorkspaceService;
import com.sableos.core.filechange.WorkspaceCleanupResult;
import com.sableos.core.security.Principal;
import java.util.List;
import java.util.Optional;

/**
 * 未装配 025 时的评测工作区替身：每次调用都明确失败。
 *
 * <p>为什么不是「静默返回临时目录」：评测的隔离依赖任务工作区边界（{@code TaskWorkspaceContext}）。没有 025 就没有边界，
 * 伪造一个会让「隔离生效」变成一句空话。宁可让该题落 {@code ERROR} 并写明原因，也不要跑一个没有边界的工作区。
 */
final class UnavailableTaskWorkspaceServiceImpl implements TaskWorkspaceService {

  /** 固定原因码：评测工作区不可用时写进 {@code failureReasons}。 */
  static final String UNAVAILABLE = "EVAL_WORKSPACE_UNAVAILABLE: 未装配 TaskWorkspaceService（025）";

  @Override
  public TaskWorkspace createOrBind(CreateTaskWorkspaceCommand command, Principal principal) {
    throw new IllegalStateException(UNAVAILABLE);
  }

  @Override
  public Optional<TaskWorkspace> get(String workspaceId, Principal principal) {
    return Optional.empty();
  }

  @Override
  public WorkspaceCleanupResult cleanup(String workspaceId, boolean force, Principal principal) {
    return new WorkspaceCleanupResult(
        workspaceId, null, false, List.of(), List.of(), 0, UNAVAILABLE);
  }
}
