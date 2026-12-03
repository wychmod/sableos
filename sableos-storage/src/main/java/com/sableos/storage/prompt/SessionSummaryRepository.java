package com.sableos.storage.prompt;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

/** session_summaries 仓库；所有查询按会话过滤，版本号倒序读取。 */
public interface SessionSummaryRepository extends JpaRepository<SessionSummaryEntity, Long> {

  /** 会话最新一条 ACTIVE 摘要。 */
  Optional<SessionSummaryEntity> findFirstBySessionIdAndStatusOrderBySummaryVersionDesc(
      String sessionId, String status);

  /** 会话全部摘要审计记录，按版本号倒序。 */
  List<SessionSummaryEntity> findBySessionIdOrderBySummaryVersionDesc(String sessionId);

  /** 同会话当前最大版本号（首次为 0）。 */
  @Query(
      "select coalesce(max(s.summaryVersion), 0) from SessionSummaryEntity s where s.sessionId = :sessionId")
  int maxVersion(String sessionId);

  /** 单事务内把同会话全部 ACTIVE 置为 SUPERSEDED。 */
  @Modifying
  @Transactional(rollbackFor = Exception.class)
  @Query(
      "update SessionSummaryEntity s set s.status = 'SUPERSEDED' "
          + "where s.sessionId = :sessionId and s.status = 'ACTIVE'")
  int supersedeActive(String sessionId);
}
