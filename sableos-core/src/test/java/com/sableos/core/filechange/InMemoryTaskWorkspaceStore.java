package com.sableos.core.filechange;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** {@link TaskWorkspaceStore} 的内存实现（025 测试夹具）。活动根路径唯一约束由调用方自行保证。 */
public final class InMemoryTaskWorkspaceStore implements TaskWorkspaceStore {

  private final Map<String, TaskWorkspace> byId = new ConcurrentHashMap<>();

  @Override
  public void insert(TaskWorkspace workspace) {
    byId.put(workspace.workspaceId(), workspace);
  }

  @Override
  public Optional<TaskWorkspace> findById(String workspaceId) {
    return Optional.ofNullable(byId.get(workspaceId));
  }

  @Override
  public Optional<TaskWorkspace> findActiveByRootPath(String normalizedRootPath) {
    return byId.values().stream()
        .filter(w -> w.status() == TaskWorkspaceStatus.ACTIVE)
        .filter(w -> FilePaths.normalize(w.rootPath()).equals(normalizedRootPath))
        .findFirst();
  }

  @Override
  public Optional<TaskWorkspace> findActiveByRunId(String runId) {
    if (runId == null || runId.isBlank()) {
      return Optional.empty();
    }
    return byId.values().stream()
        .filter(w -> w.status() == TaskWorkspaceStatus.ACTIVE)
        .filter(w -> runId.equals(w.runId()))
        .findFirst();
  }

  @Override
  public void updateStatus(
      String workspaceId,
      TaskWorkspaceStatus status,
      String cleanupReason,
      String cleanedBy,
      Instant cleanedAt) {
    TaskWorkspace current = byId.get(workspaceId);
    if (current == null) {
      return;
    }
    byId.put(
        workspaceId,
        new TaskWorkspace(
            current.workspaceId(),
            current.workOrderId(),
            current.runId(),
            current.sessionId(),
            current.ownerPrincipalId(),
            current.type(),
            current.rootPath(),
            current.sourceRepoPath(),
            current.baseRef(),
            current.branchName(),
            status,
            cleanupReason,
            cleanedBy,
            current.createdAt(),
            cleanedAt == null ? current.updatedAt() : cleanedAt,
            cleanedAt));
  }
}
