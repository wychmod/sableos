package com.sableos.storage;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

/** tool_invocations 仓库。按 runId 和 toolCallId 对账。 */
public interface ToolInvocationRepository extends JpaRepository<ToolInvocation, Long> {

  List<ToolInvocation> findByRunIdOrderByIdAsc(String runId);

  List<ToolInvocation> findByRunIdAndToolCallId(String runId, String toolCallId);
}
