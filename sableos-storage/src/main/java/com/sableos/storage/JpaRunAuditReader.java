package com.sableos.storage;

import com.sableos.core.provider.FinishReason;
import com.sableos.core.provider.Usage;
import com.sableos.core.recovery.FailureCategory;
import com.sableos.core.recovery.RecoveryAction;
import com.sableos.core.run.RunAuditReader;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.security.ToolAuditArgumentMinimizer;
import java.util.List;

/** 按 runId 读取审计，并在读出时脱敏错误文本。 */
public class JpaRunAuditReader implements RunAuditReader {

  private final LlmCallRepository llmCalls;
  private final ToolInvocationRepository toolInvocations;
  private final SensitiveDataSanitizer sanitizer;

  public JpaRunAuditReader(
      LlmCallRepository llmCalls,
      ToolInvocationRepository toolInvocations,
      SensitiveDataSanitizer sanitizer) {
    this.llmCalls = llmCalls;
    this.toolInvocations = toolInvocations;
    this.sanitizer = sanitizer == null ? new SensitiveDataSanitizer(List.of()) : sanitizer;
  }

  @Override
  public RunAuditSnapshot readByRunId(String runId) {
    List<LlmCallAuditRecord> calls =
        llmCalls.findByRunIdOrderByIdAsc(runId).stream().map(this::toLlm).toList();
    List<ToolInvocationAuditRecord> tools =
        toolInvocations.findByRunIdOrderByIdAsc(runId).stream().map(this::toTool).toList();
    return new RunAuditSnapshot(runId, calls, tools);
  }

  /** 按主键描述一条模型审计，供历史行核对关联标志。 */
  public LlmCallAuditRecord describeLlmCall(long id) {
    return llmCalls.findById(id).map(this::toLlm).orElse(null);
  }

  private LlmCallAuditRecord toLlm(LlmCall call) {
    Usage usage = null;
    if (call.getPromptTokens() != null
        || call.getCompletionTokens() != null
        || call.getTotalTokens() != null
        || call.getCacheReadTokens() != null
        || call.getCacheWriteTokens() != null) {
      usage =
          new Usage(
              call.getPromptTokens(),
              call.getCompletionTokens(),
              call.getTotalTokens(),
              call.getCacheReadTokens(),
              call.getCacheWriteTokens());
    }
    return new LlmCallAuditRecord(
        call.getId(),
        call.getSessionId(),
        call.getRunId(),
        RunAuditReader.associationAvailable(call.getRunId()),
        call.getAttemptIndex(),
        call.getProvider(),
        call.getModel(),
        usage,
        call.getTraceId(),
        call.isSuccess(),
        sanitize(call.getErrorMessage()),
        call.getDurationMs(),
        call.getCreatedAt(),
        parseFinishReason(call.getFinishReason()),
        parseEnum(FailureCategory.class, call.getFailureCategory()),
        parseEnum(RecoveryAction.class, call.getRecoveryAction()));
  }

  private static FinishReason parseFinishReason(String value) {
    return parseEnum(FinishReason.class, value);
  }

  private static <E extends Enum<E>> E parseEnum(Class<E> type, String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    try {
      return Enum.valueOf(type, value);
    } catch (IllegalArgumentException unknown) {
      return null;
    }
  }

  private ToolInvocationAuditRecord toTool(ToolInvocation invocation) {
    boolean minimized = ToolAuditArgumentMinimizer.isMinimized(invocation.getInputJson());
    return new ToolInvocationAuditRecord(
        invocation.getId(),
        invocation.getSessionId(),
        invocation.getRunId(),
        RunAuditReader.associationAvailable(invocation.getRunId()),
        invocation.getToolCallId(),
        invocation.getExecutionMode(),
        invocation.getToolName(),
        invocation.isSuccess(),
        sanitize(invocation.getErrorMessage()),
        invocation.getDurationMs(),
        invocation.getTraceId(),
        invocation.getCreatedAt(),
        minimized,
        // 048：只在已最小化行回填摘要，且读出时再脱敏一遍（纵深防御，与 errorMessage 同一先例）。
        minimized ? sanitize(invocation.getInputJson()) : null);
  }

  private String sanitize(String value) {
    if (value == null) {
      return null;
    }
    return sanitizer.sanitize(value).text();
  }
}
