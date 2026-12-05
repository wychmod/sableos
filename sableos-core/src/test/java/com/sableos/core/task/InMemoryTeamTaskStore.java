package com.sableos.core.task;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 测试用内存 {@link TeamTaskStore}（024）。
 *
 * <p>忠实复现三条存储层语义：行级条件版本 CAS、依赖边与审计同事务落库、 {@code (scopeId, idempotencyKey)} 唯一约束。 事务用「先算后落」 模拟：CAS
 * 未命中或唯一约束冲突时不写任何一行。
 */
public final class InMemoryTeamTaskStore implements TeamTaskStore {

  private final Map<String, TeamTask> tasks = new LinkedHashMap<>();
  private final Map<String, List<TeamTaskDependency>> dependencies = new LinkedHashMap<>();
  private final List<TeamTaskAuditEntry> audit = new ArrayList<>();
  private long auditSequence;

  /** 让并发用例对齐时序；测试在拿到任务前调用。 */
  public synchronized void awaitQuiescent() {
    // 内存实现天然串行化；此方法只作为测试里的显式同步点。
  }

  @Override
  public synchronized CreateResult create(
      TeamTask task, List<TeamTaskDependency> edges, TeamTaskAuditEntry auditEntry) {
    if (auditEntry.idempotencyKey() != null
        && findAuditByIdempotencyKey(task.scopeId(), auditEntry.idempotencyKey()).isPresent()) {
      return new CreateResult(
          null,
          findAuditByIdempotencyKey(task.scopeId(), auditEntry.idempotencyKey()).orElseThrow());
    }
    tasks.put(task.taskId(), task);
    dependencies.put(task.taskId(), new ArrayList<>(edges == null ? List.of() : edges));
    appendAudit(auditEntry);
    return new CreateResult(task, null);
  }

  @Override
  public synchronized Optional<TeamTask> findById(String taskId) {
    return Optional.ofNullable(tasks.get(taskId)).map(this::withEdges);
  }

  @Override
  public synchronized List<TeamTask> findByScopeId(String scopeId) {
    List<TeamTask> result = new ArrayList<>();
    for (TeamTask task : tasks.values()) {
      if (task.scopeId().equals(scopeId)) {
        result.add(withEdges(task));
      }
    }
    result.sort(Comparator.comparing(TeamTask::createdAt).thenComparing(TeamTask::taskId));
    return List.copyOf(result);
  }

  @Override
  public synchronized List<TeamTaskDependency> findDependenciesByScopeId(String scopeId) {
    List<TeamTaskDependency> result = new ArrayList<>();
    for (List<TeamTaskDependency> edges : dependencies.values()) {
      for (TeamTaskDependency edge : edges) {
        if (edge.scopeId().equals(scopeId)) {
          result.add(edge);
        }
      }
    }
    return List.copyOf(result);
  }

  @Override
  public synchronized UpdateResult compareAndUpdate(
      String taskId,
      long expectedVersion,
      TeamTask updatedState,
      List<TeamTaskDependency> replaceDependencies,
      TeamTaskAuditEntry auditEntry) {
    TeamTask current = tasks.get(taskId);
    if (current == null || current.version() != expectedVersion) {
      return new UpdateResult(null, null);
    }
    if (auditEntry.idempotencyKey() != null) {
      Optional<TeamTaskAuditEntry> clash =
          findAuditByIdempotencyKey(updatedState.scopeId(), auditEntry.idempotencyKey());
      if (clash.isPresent()) {
        return new UpdateResult(null, clash.get());
      }
    }
    TeamTask next = withVersion(updatedState, expectedVersion + 1);
    tasks.put(taskId, next);
    if (replaceDependencies != null) {
      dependencies.put(taskId, new ArrayList<>(replaceDependencies));
    }
    appendAudit(withVersion(auditEntry, expectedVersion + 1));
    return new UpdateResult(withEdges(next), null);
  }

  @Override
  public synchronized Optional<TeamTaskAuditEntry> findAuditByIdempotencyKey(
      String scopeId, String idempotencyKey) {
    if (idempotencyKey == null) {
      return Optional.empty();
    }
    for (TeamTaskAuditEntry entry : audit) {
      if (entry.scopeId().equals(scopeId) && idempotencyKey.equals(entry.idempotencyKey())) {
        return Optional.of(entry);
      }
    }
    return Optional.empty();
  }

  @Override
  public synchronized List<TeamTaskAuditEntry> findAuditByTaskId(String taskId) {
    List<TeamTaskAuditEntry> result = new ArrayList<>();
    for (TeamTaskAuditEntry entry : audit) {
      if (entry.taskId().equals(taskId)) {
        result.add(entry);
      }
    }
    return List.copyOf(result);
  }

  @Override
  public synchronized List<TeamTaskAuditEntry> findAuditByScopeId(String scopeId) {
    List<TeamTaskAuditEntry> result = new ArrayList<>();
    for (TeamTaskAuditEntry entry : audit) {
      if (entry.scopeId().equals(scopeId)) {
        result.add(entry);
      }
    }
    return List.copyOf(result);
  }

  private void appendAudit(TeamTaskAuditEntry entry) {
    auditSequence++;
    audit.add(
        new TeamTaskAuditEntry(
            auditSequence,
            entry.taskId(),
            entry.scopeId(),
            entry.action(),
            entry.actorPrincipalId(),
            entry.fromStatus(),
            entry.toStatus(),
            entry.fromVersion(),
            entry.toVersion(),
            entry.detail(),
            entry.idempotencyKey(),
            entry.requestFingerprint(),
            entry.traceId(),
            entry.createdAt()));
  }

  private static TeamTaskAuditEntry withVersion(TeamTaskAuditEntry entry, long toVersion) {
    return new TeamTaskAuditEntry(
        entry.id(),
        entry.taskId(),
        entry.scopeId(),
        entry.action(),
        entry.actorPrincipalId(),
        entry.fromStatus(),
        entry.toStatus(),
        entry.fromVersion(),
        toVersion,
        entry.detail(),
        entry.idempotencyKey(),
        entry.requestFingerprint(),
        entry.traceId(),
        entry.createdAt());
  }

  private static TeamTask withVersion(TeamTask task, long version) {
    return new TeamTask(
        task.taskId(),
        task.scopeId(),
        task.scopeType(),
        task.workOrderId(),
        task.childRunId(),
        task.sessionId(),
        task.title(),
        task.description(),
        task.status(),
        task.assigneePrincipalId(),
        task.createdByPrincipalId(),
        task.blockedReason(),
        version,
        task.dependsOnTaskIds(),
        task.createdAt(),
        task.updatedAt(),
        task.completedAt());
  }

  private TeamTask withEdges(TeamTask task) {
    List<TeamTaskDependency> edges = dependencies.getOrDefault(task.taskId(), List.of());
    List<String> ids = new ArrayList<>(edges.size());
    for (TeamTaskDependency edge : edges) {
      ids.add(edge.dependsOnTaskId());
    }
    return new TeamTask(
        task.taskId(),
        task.scopeId(),
        task.scopeType(),
        task.workOrderId(),
        task.childRunId(),
        task.sessionId(),
        task.title(),
        task.description(),
        task.status(),
        task.assigneePrincipalId(),
        task.createdByPrincipalId(),
        task.blockedReason(),
        task.version(),
        List.copyOf(ids),
        task.createdAt(),
        task.updatedAt(),
        task.completedAt());
  }

  /** 供测试直接落一条任务（绕过服务层，用于夹具准备）。 */
  public synchronized TeamTask seed(TeamTask task, List<TeamTaskDependency> edges) {
    tasks.put(task.taskId(), task);
    dependencies.put(task.taskId(), new ArrayList<>(edges == null ? List.of() : edges));
    return withEdges(task);
  }

  /** 审计条数（幂等与对账用例用）。 */
  public synchronized int auditSize() {
    return audit.size();
  }

  /** 最近一次写入时间（供夹具排序）。 */
  public static Instant at(long epochSecond) {
    return Instant.ofEpochSecond(epochSecond);
  }
}
