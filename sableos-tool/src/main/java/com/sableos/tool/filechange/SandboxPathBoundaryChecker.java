package com.sableos.tool.filechange;

import com.sableos.core.filechange.PathBoundaryChecker;
import com.sableos.core.filechange.TaskWorkspace;
import com.sableos.core.filechange.TaskWorkspaceBoundaryException;
import com.sableos.core.filechange.TaskWorkspaceContext;
import com.sableos.tool.sandbox.ActionType;
import com.sableos.tool.sandbox.Sandbox;
import com.sableos.tool.sandbox.SandboxAction;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.nio.file.Path;
import java.util.Objects;

/**
 * {@link PathBoundaryChecker} 的生产实现（025）：{@code Sandbox.enforce} ∩ 活动任务工作区根。
 *
 * <p>只<b>收紧</b>边界，绝不放大沙箱策略：requested 与锁内重解析的 resolvedReal 都要先过既有白名单； 存在活动 {@link TaskWorkspace}
 * 时，再额外要求两者都落在该任务根目录内（越界即 403）。
 */
public final class SandboxPathBoundaryChecker implements PathBoundaryChecker {

  private final Sandbox sandbox;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：sandbox 是注入的协作者，本类不暴露它、也不返回其内部集合。" + "撤销条件：新增暴露该字段的 getter。")
  public SandboxPathBoundaryChecker(Sandbox sandbox) {
    this.sandbox = Objects.requireNonNull(sandbox, "sandbox 不能为空");
  }

  @Override
  public void verifyRead(Path requestedPath, Path resolvedRealPath) {
    verify(ActionType.FILE_READ, requestedPath, resolvedRealPath);
  }

  @Override
  public void verifyWrite(Path requestedPath, Path resolvedRealPath) {
    verify(ActionType.FILE_WRITE, requestedPath, resolvedRealPath);
  }

  private void verify(ActionType actionType, Path requestedPath, Path resolvedRealPath) {
    sandbox.enforce(new SandboxAction(actionType, requestedPath.toString()));
    sandbox.enforce(new SandboxAction(actionType, resolvedRealPath.toString()));
    TaskWorkspace workspace = TaskWorkspaceContext.current();
    if (workspace == null) {
      return;
    }
    requireWithinWorkspace(workspace, requestedPath);
    requireWithinWorkspace(workspace, resolvedRealPath);
  }

  private static void requireWithinWorkspace(TaskWorkspace workspace, Path candidate) {
    Path root = workspace.rootPath().toAbsolutePath().normalize();
    Path normalized = candidate.toAbsolutePath().normalize();
    if (!normalized.startsWith(root)) {
      throw new TaskWorkspaceBoundaryException(workspace.workspaceId());
    }
  }
}
