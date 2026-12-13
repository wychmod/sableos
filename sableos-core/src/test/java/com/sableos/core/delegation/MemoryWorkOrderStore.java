package com.sableos.core.delegation;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** 测试用内存工单存储：唯一约束与单终态 CAS 语义与 JPA 实现一致。 */
public final class MemoryWorkOrderStore implements WorkOrderStore {

  private final ConcurrentMap<String, WorkOrder> rows = new ConcurrentHashMap<>();

  @Override
  public CreateResult createOrGetExisting(WorkOrder candidate) {
    for (WorkOrder existing : rows.values()) {
      boolean sameKey =
          existing.parentRunId().equals(candidate.parentRunId())
              && existing.idempotencyKey().equals(candidate.idempotencyKey());
      if (sameKey) {
        return new CreateResult(existing, false);
      }
    }
    WorkOrder previous = rows.putIfAbsent(candidate.workOrderId(), candidate);
    if (previous != null) {
      return new CreateResult(previous, false);
    }
    return new CreateResult(candidate, true);
  }

  @Override
  public Optional<WorkOrder> findById(String workOrderId) {
    return Optional.ofNullable(rows.get(workOrderId));
  }

  @Override
  public Optional<WorkOrder> findByChildRunId(String childRunId) {
    return rows.values().stream().filter(row -> row.childRunId().equals(childRunId)).findFirst();
  }

  @Override
  public List<WorkOrder> findByParentRunId(String parentRunId) {
    List<WorkOrder> result = new ArrayList<>();
    for (WorkOrder row : rows.values()) {
      if (row.parentRunId().equals(parentRunId)) {
        result.add(row);
      }
    }
    result.sort((a, b) -> a.createdAt().compareTo(b.createdAt()));
    return List.copyOf(result);
  }

  @Override
  public int countByParentRunId(String parentRunId) {
    return findByParentRunId(parentRunId).size();
  }

  @Override
  public int countActiveByParentRunId(String parentRunId) {
    int count = 0;
    for (WorkOrder row : findByParentRunId(parentRunId)) {
      if (!row.status().isTerminal()) {
        count++;
      }
    }
    return count;
  }

  @Override
  public List<WorkOrder> findByParentSessionId(String parentSessionId) {
    List<WorkOrder> result = new ArrayList<>();
    for (WorkOrder row : rows.values()) {
      if (row.parentSessionId().equals(parentSessionId)) {
        result.add(row);
      }
    }
    result.sort((a, b) -> b.createdAt().compareTo(a.createdAt()));
    return List.copyOf(result);
  }

  @Override
  public List<WorkOrder> findByChildSessionId(String childSessionId) {
    List<WorkOrder> result = new ArrayList<>();
    for (WorkOrder row : rows.values()) {
      if (row.childSessionId().equals(childSessionId)) {
        result.add(row);
      }
    }
    result.sort((a, b) -> a.createdAt().compareTo(b.createdAt()));
    return List.copyOf(result);
  }

  @Override
  public boolean markRunning(String workOrderId, Instant startedAt, Instant updatedAt) {
    return cas(workOrderId, WorkOrderStatus.CREATED, WorkOrderStatus.RUNNING, startedAt, updatedAt);
  }

  @Override
  public boolean markWaitingInput(String workOrderId, long activeDurationMs, Instant updatedAt) {
    return cas(
        workOrderId, WorkOrderStatus.RUNNING, WorkOrderStatus.WAITING_INPUT, null, updatedAt);
  }

  @Override
  public boolean resumeRunning(String workOrderId, Instant updatedAt) {
    return cas(
        workOrderId, WorkOrderStatus.WAITING_INPUT, WorkOrderStatus.RUNNING, null, updatedAt);
  }

  @Override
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
    if (!terminalStatus.isTerminal()) {
      throw new IllegalArgumentException("只接受终态");
    }
    WorkOrder current = rows.get(workOrderId);
    if (current == null || current.status().isTerminal()) {
      return false;
    }
    rows.put(
        workOrderId,
        new WorkOrder(
            current.workOrderId(),
            current.parentRunId(),
            current.parentSessionId(),
            current.childRunId(),
            current.childSessionId(),
            current.idempotencyKey(),
            current.requestFingerprint(),
            current.parentProfileName(),
            current.targetProfileName(),
            current.mode(),
            current.depth(),
            current.ownerPrincipalId(),
            current.traceId(),
            current.taskTitle(),
            current.taskInputJson(),
            current.grantedTools(),
            current.workspaceId(),
            current.budgetMs(),
            terminalStatus,
            resultSummary,
            errorMessage,
            activeDurationMs,
            promptTokens,
            completionTokens,
            totalTokens,
            current.createdAt(),
            current.startedAt(),
            finishedAt,
            finishedAt,
            current.sourceWorkOrderId()));
    return true;
  }

  private boolean cas(
      String workOrderId,
      WorkOrderStatus expected,
      WorkOrderStatus next,
      Instant startedAt,
      Instant updatedAt) {
    WorkOrder current = rows.get(workOrderId);
    if (current == null || current.status() != expected) {
      return false;
    }
    rows.put(
        workOrderId,
        new WorkOrder(
            current.workOrderId(),
            current.parentRunId(),
            current.parentSessionId(),
            current.childRunId(),
            current.childSessionId(),
            current.idempotencyKey(),
            current.requestFingerprint(),
            current.parentProfileName(),
            current.targetProfileName(),
            current.mode(),
            current.depth(),
            current.ownerPrincipalId(),
            current.traceId(),
            current.taskTitle(),
            current.taskInputJson(),
            current.grantedTools(),
            current.workspaceId(),
            current.budgetMs(),
            next,
            current.resultSummary(),
            current.errorMessage(),
            current.activeDurationMs(),
            current.promptTokens(),
            current.completionTokens(),
            current.totalTokens(),
            current.createdAt(),
            startedAt == null ? current.startedAt() : startedAt,
            current.finishedAt(),
            updatedAt,
            current.sourceWorkOrderId()));
    return true;
  }
}
