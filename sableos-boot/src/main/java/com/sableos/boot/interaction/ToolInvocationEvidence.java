package com.sableos.boot.interaction;

import com.sableos.core.interaction.ActionReconciliationProbe;
import com.sableos.core.interaction.ExecutionOutcome;
import com.sableos.core.interaction.RunInteraction;
import com.sableos.core.run.RunRecord;
import com.sableos.core.tool.ToolExecutionMode;
import com.sableos.core.tool.ToolInvocationAuditEntry;
import com.sableos.core.tool.ToolInvocationAuditor;
import com.sableos.core.tool.ToolInvocationIdLookup;
import com.sableos.storage.ToolInvocation;
import com.sableos.storage.ToolInvocationRepository;
import java.util.List;

/** 用 {@code tool_invocations} 做两件事：批准执行后回写主键，以及启动时判断 DISPATCHING/UNKNOWN 是否已有完成证据。 */
public final class ToolInvocationEvidence
    implements ToolInvocationIdLookup, ActionReconciliationProbe {

  private static final String UNKNOWN_MESSAGE = "已批准动作可能已对外执行但结果未确认，为避免重复投递未自动重放";

  private final ToolInvocationRepository repository;
  private final ToolInvocationAuditor auditor;

  public ToolInvocationEvidence(
      ToolInvocationRepository repository, ToolInvocationAuditor auditor) {
    this.repository = repository;
    this.auditor = auditor;
  }

  @Override
  public Long findLatestId(String runId, String toolCallId) {
    ToolInvocation latest = latest(runId, toolCallId);
    return latest == null ? null : latest.getId();
  }

  @Override
  public ReconciliationResult reconcile(RunRecord run, RunInteraction interaction) {
    String toolCallId = interaction == null ? null : interaction.toolCallId();
    ToolInvocation latest = latest(run == null ? null : run.runId(), toolCallId);
    if (latest != null && latest.getId() != null) {
      return new ReconciliationResult(
          ExecutionOutcome.CONFIRMED, latest.getId(), "TOOL_INVOCATION");
    }
    recordSkipped(run, interaction);
    return new ReconciliationResult(ExecutionOutcome.UNKNOWN, null, "NO_TOOL_INVOCATION");
  }

  private ToolInvocation latest(String runId, String toolCallId) {
    if (runId == null || runId.isBlank() || toolCallId == null || toolCallId.isBlank()) {
      return null;
    }
    List<ToolInvocation> rows = repository.findByRunIdAndToolCallId(runId, toolCallId);
    ToolInvocation latest = null;
    for (ToolInvocation row : rows) {
      if (row.getId() != null) {
        latest = row;
      }
    }
    return latest;
  }

  private void recordSkipped(RunRecord run, RunInteraction interaction) {
    if (auditor == null || run == null || interaction == null) {
      return;
    }
    String toolName = interaction.toolName();
    auditor.record(
        new ToolInvocationAuditEntry(
            interaction.sessionId() == null ? run.sessionId() : interaction.sessionId(),
            run.runId(),
            interaction.toolCallId(),
            ToolExecutionMode.SKIPPED,
            toolName == null || toolName.isBlank() ? "unknown" : toolName,
            null,
            null,
            false,
            UNKNOWN_MESSAGE,
            0L));
  }
}
