package com.sableos.storage.task;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.task.TaskScopeType;
import com.sableos.core.task.TeamTask;
import com.sableos.core.task.TeamTaskAuditEntry;
import com.sableos.core.task.TeamTaskDependency;
import com.sableos.core.task.TeamTaskStatus;
import com.sableos.core.task.TeamTaskStore;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@link TeamTaskStore} 的 JPA 实现（024）。
 *
 * <p>写路径用 {@link TransactionTemplate} 显式开事务，而不是方法级 {@code @Transactional}：幂等键唯一索引冲突时事务必须先回滚干净，
 * 回查才能读到并发方已提交的审计行（与 {@code JpaWorkOrderStore.createOrGetExisting} 同范式）。任务行、依赖边与审计行在同一事务内落库。
 */
public class JpaTeamTaskStore implements TeamTaskStore {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final TypeReference<Map<String, Object>> DETAIL_MAP = new TypeReference<>() {};

  private final TeamTaskRepository taskRepository;
  private final TeamTaskDependencyRepository dependencyRepository;
  private final TeamTaskAuditRepository auditRepository;
  private final TransactionTemplate transactionTemplate;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：三个仓储与事务管理器都是注入的 Spring Data / Spring 事务协作者，本类不暴露它们、"
              + "也不返回其内部集合。撤销条件：新增暴露这些字段的 getter。")
  public JpaTeamTaskStore(
      TeamTaskRepository taskRepository,
      TeamTaskDependencyRepository dependencyRepository,
      TeamTaskAuditRepository auditRepository,
      PlatformTransactionManager transactionManager) {
    this.taskRepository = taskRepository;
    this.dependencyRepository = dependencyRepository;
    this.auditRepository = auditRepository;
    this.transactionTemplate = new TransactionTemplate(transactionManager);
  }

  // ---------- 读 ----------

  @Override
  public Optional<TeamTask> findById(String taskId) {
    return taskRepository.findById(taskId).map(entity -> toDomain(entity, dependencyIdsOf(taskId)));
  }

  @Override
  public List<TeamTask> findByScopeId(String scopeId) {
    List<TeamTaskEntity> rows = taskRepository.findByScopeIdOrderByCreatedAtAscTaskIdAsc(scopeId);
    Map<String, List<String>> dependsOn = dependencyIdsByTask(scopeId);
    List<TeamTask> result = new ArrayList<>(rows.size());
    for (TeamTaskEntity row : rows) {
      result.add(toDomain(row, dependsOn.getOrDefault(row.getTaskId(), List.of())));
    }
    return List.copyOf(result);
  }

  @Override
  public List<TeamTaskDependency> findDependenciesByScopeId(String scopeId) {
    List<TeamTaskDependencyEntity> rows =
        dependencyRepository.findByScopeIdOrderByTaskIdAscDependsOnTaskIdAsc(scopeId);
    List<TeamTaskDependency> result = new ArrayList<>(rows.size());
    for (TeamTaskDependencyEntity row : rows) {
      result.add(toDomain(row));
    }
    return List.copyOf(result);
  }

  @Override
  public Optional<TeamTaskAuditEntry> findAuditByIdempotencyKey(String scopeId, String key) {
    return auditRepository
        .findByScopeIdAndIdempotencyKey(scopeId, key)
        .map(JpaTeamTaskStore::toDomain);
  }

  @Override
  public List<TeamTaskAuditEntry> findAuditByTaskId(String taskId) {
    return toDomainList(auditRepository.findByTaskIdOrderByCreatedAtAscIdAsc(taskId));
  }

  @Override
  public List<TeamTaskAuditEntry> findAuditByScopeId(String scopeId) {
    return toDomainList(auditRepository.findByScopeIdOrderByCreatedAtAscIdAsc(scopeId));
  }

  // ---------- 写 ----------

  @Override
  public CreateResult create(
      TeamTask task, List<TeamTaskDependency> dependencies, TeamTaskAuditEntry auditEntry) {
    try {
      return transactionTemplate.execute(
          status -> {
            TeamTaskEntity entity = toEntity(task);
            entity.insertAsNew();
            taskRepository.saveAndFlush(entity);
            dependencyRepository.saveAllAndFlush(toDependencyEntities(dependencies));
            auditRepository.saveAndFlush(toAuditEntity(auditEntry));
            return new CreateResult(task, null);
          });
    } catch (DataIntegrityViolationException e) {
      return reloadAfterCreateConflict(task, auditEntry, e);
    } catch (JpaSystemException e) {
      return reloadAfterCreateConflict(task, auditEntry, e);
    }
  }

  private CreateResult reloadAfterCreateConflict(
      TeamTask task, TeamTaskAuditEntry auditEntry, RuntimeException cause) {
    if (auditEntry.idempotencyKey() == null || !isDuplicate(cause)) {
      throw cause;
    }
    return auditRepository
        .findByScopeIdAndIdempotencyKey(task.scopeId(), auditEntry.idempotencyKey())
        .map(existing -> new CreateResult(null, toDomain(existing)))
        .orElseThrow(() -> cause);
  }

  @Override
  public UpdateResult compareAndUpdate(
      String taskId,
      long expectedVersion,
      TeamTask updatedState,
      List<TeamTaskDependency> replaceDependencies,
      TeamTaskAuditEntry auditEntry) {
    try {
      return transactionTemplate.execute(
          status ->
              applyUpdate(taskId, expectedVersion, updatedState, replaceDependencies, auditEntry));
    } catch (DataIntegrityViolationException e) {
      return reloadAfterUpdateConflict(updatedState, auditEntry, e);
    } catch (JpaSystemException e) {
      return reloadAfterUpdateConflict(updatedState, auditEntry, e);
    }
  }

  private UpdateResult applyUpdate(
      String taskId,
      long expectedVersion,
      TeamTask updatedState,
      List<TeamTaskDependency> replaceDependencies,
      TeamTaskAuditEntry auditEntry) {
    int rows =
        taskRepository.compareAndUpdate(
            taskId,
            expectedVersion,
            updatedState.title(),
            updatedState.description(),
            updatedState.status().name(),
            updatedState.assigneePrincipalId(),
            updatedState.blockedReason(),
            updatedState.childRunId(),
            updatedState.updatedAt(),
            updatedState.completedAt());
    if (rows != 1) {
      return new UpdateResult(null, null);
    }
    if (replaceDependencies != null) {
      dependencyRepository.deleteByTaskId(taskId);
      dependencyRepository.saveAllAndFlush(toDependencyEntities(replaceDependencies));
    }
    auditRepository.saveAndFlush(toAuditEntity(auditEntry));
    return new UpdateResult(findById(taskId).orElse(updatedState), null);
  }

  private UpdateResult reloadAfterUpdateConflict(
      TeamTask updatedState, TeamTaskAuditEntry auditEntry, RuntimeException cause) {
    if (auditEntry.idempotencyKey() == null || !isDuplicate(cause)) {
      throw cause;
    }
    return auditRepository
        .findByScopeIdAndIdempotencyKey(updatedState.scopeId(), auditEntry.idempotencyKey())
        .map(existing -> new UpdateResult(null, toDomain(existing)))
        .orElseThrow(() -> cause);
  }

  // ---------- 映射 ----------

  private List<String> dependencyIdsOf(String taskId) {
    List<TeamTaskDependencyEntity> rows =
        dependencyRepository.findByTaskIdOrderByDependsOnTaskIdAsc(taskId);
    List<String> ids = new ArrayList<>(rows.size());
    for (TeamTaskDependencyEntity row : rows) {
      ids.add(row.getDependsOnTaskId());
    }
    return List.copyOf(ids);
  }

  private Map<String, List<String>> dependencyIdsByTask(String scopeId) {
    Map<String, List<String>> grouped = new LinkedHashMap<>();
    for (TeamTaskDependencyEntity row :
        dependencyRepository.findByScopeIdOrderByTaskIdAscDependsOnTaskIdAsc(scopeId)) {
      grouped
          .computeIfAbsent(row.getTaskId(), key -> new ArrayList<>())
          .add(row.getDependsOnTaskId());
    }
    return grouped;
  }

  private static TeamTask toDomain(TeamTaskEntity entity, List<String> dependsOnTaskIds) {
    return new TeamTask(
        entity.getTaskId(),
        entity.getScopeId(),
        TaskScopeType.valueOf(entity.getScopeType()),
        entity.getWorkOrderId(),
        entity.getChildRunId(),
        entity.getSessionId(),
        entity.getTitle(),
        entity.getDescription(),
        TeamTaskStatus.valueOf(entity.getStatus()),
        entity.getAssigneePrincipalId(),
        entity.getCreatedByPrincipalId(),
        entity.getBlockedReason(),
        entity.getVersion(),
        dependsOnTaskIds,
        entity.getCreatedAt(),
        entity.getUpdatedAt(),
        entity.getCompletedAt());
  }

  private static TeamTaskDependency toDomain(TeamTaskDependencyEntity entity) {
    return new TeamTaskDependency(
        entity.getTaskId(),
        entity.getDependsOnTaskId(),
        entity.getScopeId(),
        entity.getCreatedAt());
  }

  private static TeamTaskEntity toEntity(TeamTask task) {
    TeamTaskEntity entity = new TeamTaskEntity();
    entity.setTaskId(task.taskId());
    entity.setScopeId(task.scopeId());
    entity.setScopeType(task.scopeType().name());
    entity.setWorkOrderId(task.workOrderId());
    entity.setChildRunId(task.childRunId());
    entity.setSessionId(task.sessionId());
    entity.setTitle(task.title());
    entity.setDescription(task.description());
    entity.setStatus(task.status().name());
    entity.setAssigneePrincipalId(task.assigneePrincipalId());
    entity.setCreatedByPrincipalId(task.createdByPrincipalId());
    entity.setBlockedReason(task.blockedReason());
    entity.setVersion(task.version());
    entity.setCreatedAt(task.createdAt());
    entity.setUpdatedAt(task.updatedAt());
    entity.setCompletedAt(task.completedAt());
    return entity;
  }

  private static List<TeamTaskDependencyEntity> toDependencyEntities(
      List<TeamTaskDependency> dependencies) {
    List<TeamTaskDependencyEntity> entities = new ArrayList<>();
    if (dependencies == null) {
      return entities;
    }
    for (TeamTaskDependency dependency : dependencies) {
      TeamTaskDependencyEntity entity = new TeamTaskDependencyEntity();
      entity.setTaskId(dependency.taskId());
      entity.setDependsOnTaskId(dependency.dependsOnTaskId());
      entity.setScopeId(dependency.scopeId());
      entity.setCreatedAt(dependency.createdAt());
      entities.add(entity);
    }
    return entities;
  }

  private static TeamTaskAuditEntity toAuditEntity(TeamTaskAuditEntry entry) {
    TeamTaskAuditEntity entity = new TeamTaskAuditEntity();
    entity.setTaskId(entry.taskId());
    entity.setScopeId(entry.scopeId());
    entity.setAction(entry.action());
    entity.setActorPrincipalId(entry.actorPrincipalId());
    entity.setFromStatus(entry.fromStatus() == null ? null : entry.fromStatus().name());
    entity.setToStatus(entry.toStatus().name());
    entity.setFromVersion(entry.fromVersion());
    entity.setToVersion(entry.toVersion());
    entity.setDetailJson(writeDetail(entry.detail()));
    entity.setIdempotencyKey(entry.idempotencyKey());
    entity.setRequestFingerprint(entry.requestFingerprint());
    entity.setTraceId(entry.traceId());
    entity.setCreatedAt(entry.createdAt());
    return entity;
  }

  private static List<TeamTaskAuditEntry> toDomainList(List<TeamTaskAuditEntity> rows) {
    List<TeamTaskAuditEntry> result = new ArrayList<>(rows.size());
    for (TeamTaskAuditEntity row : rows) {
      result.add(toDomain(row));
    }
    return List.copyOf(result);
  }

  private static TeamTaskAuditEntry toDomain(TeamTaskAuditEntity entity) {
    return new TeamTaskAuditEntry(
        entity.getId() == null ? 0L : entity.getId(),
        entity.getTaskId(),
        entity.getScopeId(),
        entity.getAction(),
        entity.getActorPrincipalId(),
        entity.getFromStatus() == null ? null : TeamTaskStatus.valueOf(entity.getFromStatus()),
        TeamTaskStatus.valueOf(entity.getToStatus()),
        entity.getFromVersion(),
        entity.getToVersion(),
        readDetail(entity.getDetailJson()),
        entity.getIdempotencyKey(),
        entity.getRequestFingerprint(),
        entity.getTraceId(),
        entity.getCreatedAt());
  }

  private static String writeDetail(Map<String, Object> detail) {
    try {
      return MAPPER.writeValueAsString(detail == null ? Map.of() : detail);
    } catch (JsonProcessingException e) {
      throw new IllegalArgumentException("共享任务审计明细无法序列化", e);
    }
  }

  private static Map<String, Object> readDetail(String json) {
    if (json == null || json.isBlank()) {
      return Map.of();
    }
    try {
      return Map.copyOf(MAPPER.readValue(json, DETAIL_MAP));
    } catch (JsonProcessingException e) {
      return Map.of();
    }
  }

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
            || lower.contains("primarykey")
            || lower.contains("constraint failed")) {
          return true;
        }
      }
      cursor = cursor.getCause();
    }
    return false;
  }
}
