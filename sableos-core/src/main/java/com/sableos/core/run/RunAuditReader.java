package com.sableos.core.run;

import com.sableos.core.provider.Usage;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Instant;
import java.util.List;

/** 按 runId 读取模型和工具审计。 */
public interface RunAuditReader {

  RunAuditSnapshot readByRunId(String runId);

  /** 有非空 runId 才算关联可用。 */
  static boolean associationAvailable(String runId) {
    return runId != null && !runId.isBlank();
  }

  @SuppressFBWarnings(
      value = {"EI_EXPOSE_REP", "EI_EXPOSE_REP2"},
      justification = "列表在紧凑构造器里复制为不可变 List，记录本身不持有调用方的可变集合。")
  record RunAuditSnapshot(
      String runId,
      List<LlmCallAuditRecord> llmCalls,
      List<ToolInvocationAuditRecord> toolInvocations) {}

  record LlmCallAuditRecord(
      long id,
      String sessionId,
      String runId,
      boolean runAssociationAvailable,
      Integer attemptIndex,
      String provider,
      String model,
      Usage usage,
      String traceId,
      boolean success,
      String errorMessage,
      long durationMs,
      Instant createdAt) {}

  record ToolInvocationAuditRecord(
      long id,
      String sessionId,
      String runId,
      boolean runAssociationAvailable,
      String toolCallId,
      String executionMode,
      String toolName,
      boolean success,
      String errorMessage,
      long durationMs,
      String traceId,
      Instant createdAt) {}
}
