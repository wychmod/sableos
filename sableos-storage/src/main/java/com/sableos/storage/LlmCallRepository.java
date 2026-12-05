package com.sableos.storage;

import java.util.List;
import java.util.Optional;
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
}
