package com.sableos.storage;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.delegation.DelegationMode;
import com.sableos.core.delegation.WorkOrder;
import com.sableos.core.delegation.WorkOrderStatus;
import com.sableos.core.delegation.WorkOrderStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link WorkOrderStore} 的 JPA 实现。
 *
 * <p>幂等落单<b>不包外层 {@code @Transactional}</b>：插入冲突时事务必须先回滚干净，回查才能读到并发方已提交的工单行 （与 {@code
 * JpaSessionManager.getOrCreate} 同范式）。状态迁移全部走 {@link Modifying} 条件 CAS，返回受影响行数。
 */
@Repository
public class JpaWorkOrderStore implements WorkOrderStore {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {};
  private static final List<String> ACTIVE_STATUSES =
      List.of(
          WorkOrderStatus.CREATED.name(),
          WorkOrderStatus.RUNNING.name(),
          WorkOrderStatus.WAITING_INPUT.name());

  private final WorkOrderRepository repository;

  public JpaWorkOrderStore(WorkOrderRepository repository) {
    this.repository = repository;
  }

  @Override
  public CreateResult createOrGetExisting(WorkOrder candidate) {
    Optional<WorkOrderEntity> existing =
        repository.findByParentRunIdAndIdempotencyKey(
            candidate.parentRunId(), candidate.idempotencyKey());
    if (existing.isPresent()) {
      return new CreateResult(toDomain(existing.get()), false);
    }
    WorkOrderEntity entity = toEntity(candidate);
    entity.insertAsNew();
    try {
      repository.saveAndFlush(entity);
      return new CreateResult(candidate, true);
    } catch (DataIntegrityViolationException e) {
      if (!isDuplicate(e)) {
        throw e;
      }
      return reloadAfterConflict(candidate, e);
    } catch (JpaSystemException e) {
      if (!isDuplicate(e)) {
        throw e;
      }
      return reloadAfterConflict(candidate, e);
    }
  }

  private CreateResult reloadAfterConflict(WorkOrder candidate, RuntimeException cause) {
    return repository
        .findByParentRunIdAndIdempotencyKey(candidate.parentRunId(), candidate.idempotencyKey())
        .map(entity -> new CreateResult(toDomain(entity), false))
        .orElseThrow(() -> cause);
  }

  @Override
  public Optional<WorkOrder> findById(String workOrderId) {
    return repository.findById(workOrderId).map(JpaWorkOrderStore::toDomain);
  }

  @Override
  public Optional<WorkOrder> findByChildRunId(String childRunId) {
    return repository.findByChildRunId(childRunId).map(JpaWorkOrderStore::toDomain);
  }

  @Override
  public List<WorkOrder> findByParentRunId(String parentRunId) {
    List<WorkOrderEntity> rows = repository.findByParentRunIdOrderByCreatedAtAsc(parentRunId);
    List<WorkOrder> result = new ArrayList<>(rows.size());
    for (WorkOrderEntity row : rows) {
      result.add(toDomain(row));
    }
    return List.copyOf(result);
  }

  @Override
  public int countByParentRunId(String parentRunId) {
    return repository.countByParentRunId(parentRunId);
  }

  @Override
  public List<WorkOrder> findByParentSessionId(String parentSessionId) {
    List<WorkOrderEntity> rows =
        repository.findByParentSessionIdOrderByCreatedAtDesc(parentSessionId);
    List<WorkOrder> result = new ArrayList<>(rows.size());
    for (WorkOrderEntity row : rows) {
      result.add(toDomain(row));
    }
    return List.copyOf(result);
  }

  @Override
  public List<WorkOrder> findByChildSessionId(String childSessionId) {
    List<WorkOrderEntity> rows = repository.findByChildSessionIdOrderByCreatedAtAsc(childSessionId);
    List<WorkOrder> result = new ArrayList<>(rows.size());
    for (WorkOrderEntity row : rows) {
      result.add(toDomain(row));
    }
    return List.copyOf(result);
  }

  @Override
  public int countActiveByParentRunId(String parentRunId) {
    return repository.countByParentRunIdAndStatusIn(parentRunId, ACTIVE_STATUSES);
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public boolean markRunning(String workOrderId, Instant startedAt, Instant updatedAt) {
    return repository.markRunning(workOrderId, startedAt, updatedAt) == 1;
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public boolean markWaitingInput(String workOrderId, long activeDurationMs, Instant updatedAt) {
    return repository.markWaitingInput(workOrderId, activeDurationMs, updatedAt) == 1;
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public boolean resumeRunning(String workOrderId, Instant updatedAt) {
    return repository.resumeRunning(workOrderId, updatedAt) == 1;
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public boolean transitionToTerminal(
      String workOrderId,
      WorkOrderStatus terminalStatus,
      String resultSummary,
      String errorMessage,
      long activeDurationMs,
      Integer promptTokens,
      Integer completionTokens,
      Integer totalTokens,
      Instant finishedAt) {
    if (terminalStatus == null || !terminalStatus.isTerminal()) {
      throw new IllegalArgumentException("transitionToTerminal 只接受终态");
    }
    return repository.transitionToTerminal(
            workOrderId,
            terminalStatus.name(),
            resultSummary,
            errorMessage,
            activeDurationMs,
            promptTokens,
            completionTokens,
            totalTokens,
            finishedAt)
        == 1;
  }

  private static WorkOrderEntity toEntity(WorkOrder order) {
    WorkOrderEntity entity = new WorkOrderEntity();
    entity.setWorkOrderId(order.workOrderId());
    entity.setParentRunId(order.parentRunId());
    entity.setParentSessionId(order.parentSessionId());
    entity.setChildRunId(order.childRunId());
    entity.setChildSessionId(order.childSessionId());
    entity.setSourceWorkOrderId(order.sourceWorkOrderId());
    entity.setIdempotencyKey(order.idempotencyKey());
    entity.setRequestFingerprint(order.requestFingerprint());
    entity.setParentProfileName(order.parentProfileName());
    entity.setTargetProfileName(order.targetProfileName());
    entity.setMode(order.mode().name());
    entity.setDepth(order.depth());
    entity.setOwnerPrincipalId(order.ownerPrincipalId());
    entity.setTraceId(order.traceId());
    entity.setTaskTitle(order.taskTitle());
    entity.setTaskInputJson(order.taskInputJson());
    entity.setGrantedToolsJson(writeTools(order.grantedTools()));
    entity.setWorkspaceId(order.workspaceId());
    entity.setBudgetMs(order.budgetMs());
    entity.setStatus(order.status().name());
    entity.setResultSummary(order.resultSummary());
    entity.setErrorMessage(order.errorMessage());
    entity.setActiveDurationMs(order.activeDurationMs());
    entity.setPromptTokens(order.promptTokens());
    entity.setCompletionTokens(order.completionTokens());
    entity.setTotalTokens(order.totalTokens());
    entity.setCreatedAt(order.createdAt());
    entity.setStartedAt(order.startedAt());
    entity.setFinishedAt(order.finishedAt());
    entity.setUpdatedAt(order.updatedAt());
    return entity;
  }

  private static WorkOrder toDomain(WorkOrderEntity entity) {
    return new WorkOrder(
        entity.getWorkOrderId(),
        entity.getParentRunId(),
        entity.getParentSessionId(),
        entity.getChildRunId(),
        entity.getChildSessionId(),
        entity.getIdempotencyKey(),
        entity.getRequestFingerprint(),
        entity.getParentProfileName(),
        entity.getTargetProfileName(),
        DelegationMode.valueOf(entity.getMode()),
        entity.getDepth(),
        entity.getOwnerPrincipalId(),
        entity.getTraceId(),
        entity.getTaskTitle(),
        entity.getTaskInputJson(),
        readTools(entity.getGrantedToolsJson()),
        entity.getWorkspaceId(),
        entity.getBudgetMs(),
        WorkOrderStatus.valueOf(entity.getStatus()),
        entity.getResultSummary(),
        entity.getErrorMessage(),
        entity.getActiveDurationMs(),
        entity.getPromptTokens(),
        entity.getCompletionTokens(),
        entity.getTotalTokens(),
        entity.getCreatedAt(),
        entity.getStartedAt(),
        entity.getFinishedAt(),
        entity.getUpdatedAt(),
        entity.getSourceWorkOrderId());
  }

  private static String writeTools(List<String> tools) {
    try {
      return MAPPER.writeValueAsString(tools == null ? List.of() : tools);
    } catch (JsonProcessingException e) {
      throw new IllegalArgumentException("grantedTools 无法序列化", e);
    }
  }

  private static List<String> readTools(String json) {
    if (json == null || json.isBlank()) {
      return List.of();
    }
    try {
      return MAPPER.readValue(json, STRING_LIST);
    } catch (JsonProcessingException e) {
      return List.of();
    }
  }

  private static boolean isDuplicate(Throwable error) {
    Throwable cursor = error;
    while (cursor != null) {
      String message = cursor.getMessage();
      if (message != null) {
        String lower = message.toLowerCase(java.util.Locale.ROOT);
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
