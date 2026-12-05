package com.sableos.core.filechange;

/**
 * 回退的 {@code tool_invocations} 审计端口（025）。
 *
 * <p>core 不能依赖 storage，故用窄端口把「回退也落 tool_invocations」这条双审计要求交由 {@code sableos-storage} 实现。
 */
public interface FileChangeAuditSink {

  /** 记录一次回退尝试（成功与失败都记）。 */
  void recordRollback(RollbackAuditEntry entry);

  /**
   * 回退审计条目。
   *
   * @param runId 运行标识
   * @param sessionId 会话标识
   * @param changeId 被回退的变更标识
   * @param toolName 固定为 {@code file_change_rollback}
   * @param toolCallId 回退 traceId（无独立 tool_call_id 时用它对账）
   * @param principalId 执行回退的已验证主体 ID
   * @param traceId 链路标识
   * @param success 是否成功恢复
   * @param outcome {@link RollbackItemOutcome} 名称
   * @param detail 固定话术，不含文件内容
   * @param durationMs 耗时
   */
  record RollbackAuditEntry(
      String runId,
      String sessionId,
      String changeId,
      String toolName,
      String toolCallId,
      String principalId,
      String traceId,
      boolean success,
      String outcome,
      String detail,
      long durationMs) {}
}
