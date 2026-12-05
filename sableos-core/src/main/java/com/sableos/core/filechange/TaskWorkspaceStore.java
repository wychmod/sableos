package com.sableos.core.filechange;

import java.time.Instant;
import java.util.Optional;

/** 任务工作区存储接口（025），由 {@code sableos-storage} 的 {@code JpaTaskWorkspaceStore} 实现。 */
public interface TaskWorkspaceStore {

  void insert(TaskWorkspace workspace);

  Optional<TaskWorkspace> findById(String workspaceId);

  /** 按规范真实路径查 {@code ACTIVE} 工作区（表内唯一）。 */
  Optional<TaskWorkspace> findActiveByRootPath(String normalizedRootPath);

  /**
   * 按运行标识查该运行当前绑定的 {@code ACTIVE} 工作区。
   *
   * <p>生产链路靠它在工具执行期把任务根装进 {@link TaskWorkspaceContext}——没有这一查，FR-006 的目录隔离在生产上不成立。
   */
  Optional<TaskWorkspace> findActiveByRunId(String runId);

  void updateStatus(
      String workspaceId,
      TaskWorkspaceStatus status,
      String cleanupReason,
      String cleanedBy,
      Instant cleanedAt);
}
