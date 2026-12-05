package com.sableos.storage.filechange;

import com.sableos.core.filechange.TaskWorkspace;
import com.sableos.core.filechange.TaskWorkspaceStatus;
import com.sableos.core.filechange.TaskWorkspaceStore;
import com.sableos.core.filechange.TaskWorkspaceType;
import com.sableos.core.filechange.WorkspaceConflictException;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.transaction.annotation.Transactional;

/** {@link TaskWorkspaceStore} 的 JPA 实现（025）。 */
public class JpaTaskWorkspaceStore implements TaskWorkspaceStore {

  private final TaskWorkspaceRepository repository;
  private final Clock clock;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：repository 与 clock 是注入的 Spring 协作者，本类不暴露它们、也不返回其内部集合。" + "撤销条件：新增暴露这些字段的 getter。")
  public JpaTaskWorkspaceStore(TaskWorkspaceRepository repository, Clock clock) {
    this.repository = repository;
    this.clock = clock == null ? Clock.systemUTC() : clock;
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public void insert(TaskWorkspace workspace) {
    TaskWorkspaceEntity entity = new TaskWorkspaceEntity();
    entity.setWorkspaceId(workspace.workspaceId());
    entity.setWorkOrderId(workspace.workOrderId());
    entity.setRunId(workspace.runId());
    entity.setSessionId(workspace.sessionId());
    entity.setOwnerPrincipalId(workspace.ownerPrincipalId());
    entity.setWorkspaceType(workspace.type().name());
    entity.setRootPath(normalize(workspace.rootPath()));
    entity.setSourceRepoPath(
        workspace.sourceRepoPath() == null ? null : normalize(workspace.sourceRepoPath()));
    entity.setBaseRef(workspace.baseRef());
    entity.setBranchName(workspace.branchName());
    entity.setStatus(workspace.status().name());
    entity.setCleanupReason(workspace.cleanupReason());
    entity.setCleanedBy(workspace.cleanedBy());
    entity.setCreatedAt(workspace.createdAt() == null ? Instant.now(clock) : workspace.createdAt());
    entity.setUpdatedAt(workspace.updatedAt() == null ? Instant.now(clock) : workspace.updatedAt());
    entity.setCleanedAt(workspace.cleanedAt());
    entity.insertAsNew();
    try {
      repository.saveAndFlush(entity);
    } catch (DataIntegrityViolationException | JpaSystemException e) {
      // 并发创建撞上主键或活动根路径唯一索引：统一翻成 409，其余库错误原样上抛。
      if (!isDuplicate(e)) {
        throw e;
      }
      throw new WorkspaceConflictException(workspace.workspaceId());
    }
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<TaskWorkspace> findById(String workspaceId) {
    return repository.findById(workspaceId).map(JpaTaskWorkspaceStore::toWorkspace);
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<TaskWorkspace> findActiveByRootPath(String normalizedRootPath) {
    return repository
        .findByRootPathAndStatus(normalizedRootPath, TaskWorkspaceStatus.ACTIVE.name())
        .map(JpaTaskWorkspaceStore::toWorkspace);
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<TaskWorkspace> findActiveByRunId(String runId) {
    if (runId == null || runId.isBlank()) {
      return Optional.empty();
    }
    return repository
        .findFirstByRunIdAndStatus(runId, TaskWorkspaceStatus.ACTIVE.name())
        .map(JpaTaskWorkspaceStore::toWorkspace);
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public void updateStatus(
      String workspaceId,
      TaskWorkspaceStatus status,
      String cleanupReason,
      String cleanedBy,
      Instant cleanedAt) {
    repository.updateStatus(
        workspaceId,
        status.name(),
        cleanupReason,
        cleanedBy,
        cleanedAt == null ? Instant.now(clock) : cleanedAt);
  }

  private static String normalize(Path path) {
    return path.toString().replace('\\', '/');
  }

  /** 是否唯一约束 / 主键冲突（沿用 024 的判定口径，跨 SQLite 与 PostgreSQL 方言）。 */
  private static boolean isDuplicate(Throwable error) {
    Throwable cursor = error;
    while (cursor != null) {
      String message = cursor.getMessage();
      if (message != null) {
        String lower = message.toLowerCase(Locale.ROOT);
        if (lower.contains("unique constraint")
            || lower.contains("duplicate key")
            || lower.contains("duplicate entry")
            || lower.contains("primary key")
            || lower.contains("constraint failed")) {
          return true;
        }
      }
      cursor = cursor.getCause();
    }
    return false;
  }

  private static TaskWorkspace toWorkspace(TaskWorkspaceEntity entity) {
    return new TaskWorkspace(
        entity.getWorkspaceId(),
        entity.getWorkOrderId(),
        entity.getRunId(),
        entity.getSessionId(),
        entity.getOwnerPrincipalId(),
        TaskWorkspaceType.valueOf(entity.getWorkspaceType()),
        Path.of(entity.getRootPath()),
        entity.getSourceRepoPath() == null ? null : Path.of(entity.getSourceRepoPath()),
        entity.getBaseRef(),
        entity.getBranchName(),
        TaskWorkspaceStatus.valueOf(entity.getStatus()),
        entity.getCleanupReason(),
        entity.getCleanedBy(),
        entity.getCreatedAt(),
        entity.getUpdatedAt(),
        entity.getCleanedAt());
  }
}
