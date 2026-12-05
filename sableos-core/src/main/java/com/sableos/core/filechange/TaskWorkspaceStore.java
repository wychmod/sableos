package com.sableos.core.filechange;

import java.time.Instant;
import java.util.Optional;

/** 任务工作区存储接口（025），由 {@code sableos-storage} 的 {@code JpaTaskWorkspaceStore} 实现。 */
public interface TaskWorkspaceStore {

  void insert(TaskWorkspace workspace);

  Optional<TaskWorkspace> findById(String workspaceId);

  /** 按规范真实路径查 {@code ACTIVE} 工作区（表内唯一）。 */
  Optional<TaskWorkspace> findActiveByRootPath(String normalizedRootPath);

  void updateStatus(
      String workspaceId,
      TaskWorkspaceStatus status,
      String cleanupReason,
      String cleanedBy,
      Instant cleanedAt);
}
