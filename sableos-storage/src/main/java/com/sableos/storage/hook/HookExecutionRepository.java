package com.sableos.storage.hook;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * {@code hook_executions} 表的 Spring Data JPA 仓库（029）。
 *
 * <p>{@code UNIQUE (hook_id, event_id)} 是原子去重的最终屏障；{@link #complete} 是第二段短事务的收尾更新，
 * 只按主键写入终态，不做外部副作用。
 */
public interface HookExecutionRepository extends JpaRepository<HookExecutionEntity, Long> {

  Optional<HookExecutionEntity> findByHookIdAndEventId(String hookId, String eventId);

  List<HookExecutionEntity> findByRunIdOrderByCreatedAtAscIdAsc(String runId);

  @Modifying
  @Query(
      "UPDATE HookExecutionEntity e SET e.decision = :decision, e.status = :status, "
          + "e.executionMode = :executionMode, e.reason = :reason, e.durationMs = :durationMs, "
          + "e.finishedAt = :finishedAt WHERE e.id = :id")
  int complete(
      @Param("id") long id,
      @Param("decision") String decision,
      @Param("status") String status,
      @Param("executionMode") String executionMode,
      @Param("reason") String reason,
      @Param("durationMs") long durationMs,
      @Param("finishedAt") Instant finishedAt);
}
