package com.sableos.storage;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

/** llm_calls 仓库。按 runId 读取时不把别的运行算进来。 */
public interface LlmCallRepository extends JpaRepository<LlmCall, Long> {

  List<LlmCall> findByRunIdOrderByIdAsc(String runId);
}
