package com.sableos.storage;

import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

/** llm_calls 仓库。按 runId 读取时不把别的运行算进来。 */
public interface LlmCallRepository extends JpaRepository<LlmCall, Long> {

  List<LlmCall> findByRunIdOrderByIdAsc(String runId);

  /**
   * 027：取某会话最近一次调用审计。
   *
   * <p>候选提取在主运行终态之后发起，因此该会话最新的这一条即提取调用；用于回填 {@code extraction_llm_call_id}。
   */
  Optional<LlmCall> findTopBySessionIdOrderByIdDesc(String sessionId);

  /** 审计查询：按会话取一页，id 倒序；条数与偏移由 {@link Pageable} 在 SQL 侧决定。 */
  List<LlmCall> findBySessionIdOrderByIdDesc(String sessionId, Pageable pageable);

  /** 审计查询：按会话取一页，只返回 id 严格小于游标的记录（游标分页，同一秒多条不重不漏）。 */
  List<LlmCall> findBySessionIdAndIdLessThanOrderByIdDesc(
      String sessionId, long id, Pageable pageable);

  /** 审计查询：按 traceId 取一页，id 倒序。 */
  List<LlmCall> findByTraceIdOrderByIdDesc(String traceId, Pageable pageable);

  /** 审计查询：按 traceId 取一页，只返回 id 严格小于游标的记录。 */
  List<LlmCall> findByTraceIdAndIdLessThanOrderByIdDesc(String traceId, long id, Pageable pageable);
}
