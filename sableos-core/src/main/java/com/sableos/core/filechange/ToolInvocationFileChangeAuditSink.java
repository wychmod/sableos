package com.sableos.core.filechange;

import com.sableos.core.tool.ToolExecutionMode;
import com.sableos.core.tool.ToolInvocationAuditEntry;
import com.sableos.core.tool.ToolInvocationAuditor;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Objects;

/**
 * 复用 017 的 {@link ToolInvocationAuditor} 把回退写进 {@code tool_invocations}（025 的双审计要求）。
 *
 * <p>不直接依赖 storage：审计落库仍由既有 {@code JpaToolInvocationAuditor} 负责（fail-closed）。
 */
public final class ToolInvocationFileChangeAuditSink implements FileChangeAuditSink {

  private final ToolInvocationAuditor auditor;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：auditor 是注入的协作者，本类不暴露它、也不返回其内部集合。" + "撤销条件：新增暴露该字段的 getter。")
  public ToolInvocationFileChangeAuditSink(ToolInvocationAuditor auditor) {
    this.auditor = Objects.requireNonNull(auditor, "auditor 不能为空");
  }

  @Override
  public void recordRollback(RollbackAuditEntry entry) {
    auditor.record(
        new ToolInvocationAuditEntry(
            entry.sessionId(),
            entry.runId(),
            entry.toolCallId(),
            // 035：回退审计行不是一次工具 execute()，落 NOT_EXECUTED 以免计入「工具实际执行次数」。
            ToolExecutionMode.NOT_EXECUTED,
            entry.toolName(),
            inputJson(entry),
            resultJson(entry),
            entry.success(),
            entry.success() ? null : sanitize(entry.detail()),
            entry.durationMs()));
  }

  private static String inputJson(RollbackAuditEntry entry) {
    return "{\"runId\":\""
        + sanitize(entry.runId())
        + "\",\"changeId\":\""
        + sanitize(entry.changeId())
        + "\"}";
  }

  private static String resultJson(RollbackAuditEntry entry) {
    return "{\"outcome\":\""
        + sanitize(entry.outcome())
        + "\",\"detail\":\""
        + sanitize(entry.detail())
        + "\"}";
  }

  private static String sanitize(String value) {
    return value == null ? "" : value.replaceAll("[\r\n]", "_").replace("\"", "'");
  }
}
