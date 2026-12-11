package com.sableos.core.run;

import com.sableos.core.provider.FinishReason;
import com.sableos.core.provider.Usage;
import com.sableos.core.recovery.FailureCategory;
import com.sableos.core.recovery.RecoveryAction;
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
      Instant createdAt,
      FinishReason finishReason,
      FailureCategory failureCategory,
      RecoveryAction recoveryAction) {

    /** 兼容 032 前的 13 参构造（新字段为 null）。 */
    public LlmCallAuditRecord(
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
        Instant createdAt) {
      this(
          id,
          sessionId,
          runId,
          runAssociationAvailable,
          attemptIndex,
          provider,
          model,
          usage,
          traceId,
          success,
          errorMessage,
          durationMs,
          createdAt,
          null,
          null,
          null);
    }
  }

  /**
   * 一条工具审计。
   *
   * <p>048：追加 {@code inputMinimized} / {@code inputSummary}。入参原文不再对外暴露；{@code inputSummary} 只在
   * 「入库时已最小化」的行上回填（最小化后的摘要 JSON），历史原始行一律为 {@code null}——新增字段不能成为把旧明文 引出来的通道。
   *
   * @param inputMinimized 该行的 {@code input_json} 是否已是最小化形态（历史行为 false）
   * @param inputSummary 最小化后的入参摘要 JSON；历史行 / 无入参行为 null
   */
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
      Instant createdAt,
      boolean inputMinimized,
      String inputSummary) {

    /** 048 前的 12 参构造：视作「未最小化的历史行」。 */
    public ToolInvocationAuditRecord(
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
        Instant createdAt) {
      this(
          id,
          sessionId,
          runId,
          runAssociationAvailable,
          toolCallId,
          executionMode,
          toolName,
          success,
          errorMessage,
          durationMs,
          traceId,
          createdAt,
          false,
          null);
    }
  }
}
