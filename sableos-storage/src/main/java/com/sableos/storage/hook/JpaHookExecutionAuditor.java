package com.sableos.storage.hook;

import com.sableos.core.hook.HookActionType;
import com.sableos.core.hook.HookDecision;
import com.sableos.core.hook.HookExecutionAuditor;
import com.sableos.core.hook.HookExecutionMode;
import com.sableos.core.hook.HookExecutionRecord;
import com.sableos.core.hook.HookExecutionStatus;
import com.sableos.core.hook.HookPoint;
import com.sableos.core.run.RunMode;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@link HookExecutionAuditor} 的 JPA 实现（029）：两段式短事务 + 库级唯一约束原子去重。
 *
 * <p>{@link #tryClaim} 在独立 {@code REQUIRES_NEW} 短事务里插入 {@code RUNNING} 占坑行，命中 {@code UNIQUE
 * (hook_id, event_id)} 时事务干净回滚并返回空（调用方跳过执行、不覆盖原终态）；{@link #complete} 是第二段短事务，只按主键写入终态， 绝不在持事务期间执行外部
 * HTTP 或慢逻辑。全类不使用 {@code synchronized}。
 */
public class JpaHookExecutionAuditor implements HookExecutionAuditor {

  private final HookExecutionRepository repository;
  private final TransactionTemplate requiresNew;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：repository 与事务管理器都是注入的 Spring Data / Spring 事务协作者，"
              + "本类不暴露它们、也不返回其内部集合。撤销条件：新增暴露这些字段的 getter。")
  public JpaHookExecutionAuditor(
      HookExecutionRepository repository, PlatformTransactionManager transactionManager) {
    this.repository = Objects.requireNonNull(repository, "repository 不能为空");
    this.requiresNew = new TransactionTemplate(transactionManager);
    this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  @Override
  public Optional<Long> tryClaim(HookExecutionRecord initialRunningRecord) {
    Objects.requireNonNull(initialRunningRecord, "initialRunningRecord 不能为空");
    try {
      Long id =
          requiresNew.execute(
              status -> repository.saveAndFlush(toEntity(initialRunningRecord)).getId());
      return Optional.ofNullable(id);
    } catch (DataIntegrityViolationException conflict) {
      if (isDuplicate(conflict)) {
        return Optional.empty();
      }
      throw conflict;
    } catch (JpaSystemException conflict) {
      if (isDuplicate(conflict)) {
        return Optional.empty();
      }
      throw conflict;
    }
  }

  @Override
  public void complete(
      long executionId,
      HookDecision decision,
      HookExecutionStatus status,
      HookExecutionMode executionMode,
      String sanitizedReason,
      long durationMs,
      Instant finishedAt) {
    Objects.requireNonNull(status, "status 不能为空");
    Objects.requireNonNull(executionMode, "executionMode 不能为空");
    String decisionName = decision == null ? null : decision.name();
    requiresNew.executeWithoutResult(
        tx ->
            repository.complete(
                executionId,
                decisionName,
                status.name(),
                executionMode.name(),
                sanitizedReason,
                durationMs,
                finishedAt));
  }

  @Override
  public Optional<HookExecutionRecord> findByHookIdAndEventId(String hookId, String eventId) {
    if (hookId == null || eventId == null) {
      return Optional.empty();
    }
    return repository
        .findByHookIdAndEventId(hookId, eventId)
        .map(JpaHookExecutionAuditor::toRecord);
  }

  @Override
  public List<HookExecutionRecord> findByRunId(String runId) {
    if (runId == null || runId.isBlank()) {
      return List.of();
    }
    return repository.findByRunIdOrderByCreatedAtAscIdAsc(runId).stream()
        .map(JpaHookExecutionAuditor::toRecord)
        .toList();
  }

  private static HookExecutionEntity toEntity(HookExecutionRecord record) {
    HookExecutionEntity entity = new HookExecutionEntity();
    entity.setHookId(record.hookId());
    entity.setHookName(record.hookName());
    entity.setHookPoint(record.hookPoint().name());
    entity.setActionType(record.actionType().name());
    entity.setEventId(record.eventId());
    entity.setRunId(record.runId());
    entity.setSessionId(record.sessionId());
    entity.setToolCallId(record.toolCallId());
    entity.setToolName(record.toolName());
    entity.setProfileName(record.profileName());
    entity.setRunMode(record.runMode() == null ? RunMode.NORMAL.name() : record.runMode().name());
    entity.setExecutionOrder(record.executionOrder());
    entity.setDecision(record.decision() == null ? null : record.decision().name());
    entity.setStatus(
        record.status() == null ? HookExecutionStatus.RUNNING.name() : record.status().name());
    entity.setExecutionMode(
        record.executionMode() == null
            ? HookExecutionMode.REAL.name()
            : record.executionMode().name());
    entity.setReason(record.reason());
    entity.setInputSummaryJson(record.inputSummaryJson());
    entity.setDurationMs(record.durationMs());
    entity.setTraceId(record.traceId());
    entity.setCreatedAt(record.createdAt() == null ? Instant.now() : record.createdAt());
    entity.setFinishedAt(record.finishedAt());
    return entity;
  }

  private static HookExecutionRecord toRecord(HookExecutionEntity entity) {
    return new HookExecutionRecord(
        entity.getId(),
        entity.getHookId(),
        entity.getHookName(),
        HookPoint.valueOf(entity.getHookPoint()),
        HookActionType.valueOf(entity.getActionType()),
        entity.getEventId(),
        entity.getRunId(),
        entity.getSessionId(),
        entity.getToolCallId(),
        entity.getToolName(),
        entity.getProfileName(),
        RunMode.valueOf(entity.getRunMode()),
        entity.getExecutionOrder(),
        entity.getDecision() == null ? null : HookDecision.valueOf(entity.getDecision()),
        HookExecutionStatus.valueOf(entity.getStatus()),
        HookExecutionMode.valueOf(entity.getExecutionMode()),
        entity.getReason(),
        entity.getInputSummaryJson(),
        entity.getDurationMs(),
        entity.getTraceId(),
        entity.getCreatedAt(),
        entity.getFinishedAt());
  }

  private static boolean isDuplicate(Throwable error) {
    Throwable cursor = error;
    while (cursor != null) {
      String message = cursor.getMessage();
      if (message != null) {
        String lower = message.toLowerCase(Locale.ROOT);
        // 只认唯一键冲突：NOT NULL / CHECK 等约束失败必须继续抛，不能误当成「已处理」而静默丢弃。
        boolean uniqueConflict =
            lower.contains("unique constraint")
                || lower.contains("duplicate key")
                || lower.contains("duplicate entry");
        boolean dedupColumns = lower.contains("hook_id") || lower.contains("event_id");
        if (uniqueConflict && dedupColumns) {
          return true;
        }
      }
      cursor = cursor.getCause();
    }
    return false;
  }
}
