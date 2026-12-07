package com.sableos.storage;

import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

/** tool_invocations 仓库。按 runId 和 toolCallId 对账。 */
public interface ToolInvocationRepository extends JpaRepository<ToolInvocation, Long> {

  List<ToolInvocation> findByRunIdOrderByIdAsc(String runId);

  List<ToolInvocation> findByRunIdAndToolCallId(String runId, String toolCallId);

  /** 审计查询：按会话取一页，id 倒序；条数与偏移由 {@link Pageable} 在 SQL 侧决定。 */
  List<ToolInvocation> findBySessionIdOrderByIdDesc(String sessionId, Pageable pageable);

  /** 审计查询：按会话取一页，只返回 id 严格小于游标的记录（游标分页，同一秒多条不重不漏）。 */
  List<ToolInvocation> findBySessionIdAndIdLessThanOrderByIdDesc(
      String sessionId, long id, Pageable pageable);

  /** 审计查询：按 traceId 取一页，id 倒序。 */
  List<ToolInvocation> findByTraceIdOrderByIdDesc(String traceId, Pageable pageable);

  /** 审计查询：按 traceId 取一页，只返回 id 严格小于游标的记录。 */
  List<ToolInvocation> findByTraceIdAndIdLessThanOrderByIdDesc(
      String traceId, long id, Pageable pageable);
}
