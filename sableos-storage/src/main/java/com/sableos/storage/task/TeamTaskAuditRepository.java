package com.sableos.storage.task;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/** team_task_audit 仓储（024）：幂等键查重与审计流读取。 */
public interface TeamTaskAuditRepository extends JpaRepository<TeamTaskAuditEntity, Long> {

  Optional<TeamTaskAuditEntity> findByScopeIdAndIdempotencyKey(
      String scopeId, String idempotencyKey);

  List<TeamTaskAuditEntity> findByTaskIdOrderByCreatedAtAscIdAsc(String taskId);

  List<TeamTaskAuditEntity> findByScopeIdOrderByCreatedAtAscIdAsc(String scopeId);
}
