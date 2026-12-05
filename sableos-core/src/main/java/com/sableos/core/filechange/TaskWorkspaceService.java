package com.sableos.core.filechange;

import com.sableos.core.security.Principal;
import java.util.Optional;

/** 任务目录创建、可选 Git worktree 编排与安全清理（025 / FR-006）。 */
public interface TaskWorkspaceService {

  /** 创建隔离目录或条件式 Git worktree；同 {@code workspaceId} 已存在且参数一致则幂等返回，冲突抛 409。 */
  TaskWorkspace createOrBind(CreateTaskWorkspaceCommand command, Principal principal);

  Optional<TaskWorkspace> get(String workspaceId, Principal principal);

  /**
   * 清理前依次检查：
   *
   * <ol>
   *   <li>其他任务 / 运行的活动引用（非空即拒，抛 {@link WorkspaceCleanupBlockedException}）；
   *   <li>未提交改动 / 未合入提交（{@code force=false} 时非空即拒并返回完整脏文件清单；{@code force=true} 才执行强制清理并审计）。
   * </ol>
   */
  WorkspaceCleanupResult cleanup(String workspaceId, boolean force, Principal principal);
}
