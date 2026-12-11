package com.sableos.storage;

import com.sableos.core.run.RunContext;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.security.ToolAuditArgumentMinimizer;
import com.sableos.core.tool.ToolExecutionMode;
import com.sableos.core.tool.ToolInvocationAuditEntry;
import com.sableos.core.tool.ToolInvocationAuditor;
import com.sableos.core.trace.TraceContext;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * tool_invocations 落库实现（审计 day one 落库，宪法原则 VI）。
 *
 * <p>{@code trace_id} 取当前链路上下文写入（无上下文为 null；禁 UUID.randomUUID()，AGENTS.md §5.2）。 写库失败
 * fail-closed：净化后记日志并抛 {@link IllegalStateException}，绝不静默丢审计。
 *
 * <p><b>048 参数最小化</b>：{@code input_json} 在 {@code setInputJson} 之前经 {@link
 * ToolAuditArgumentMinimizer} 按工具白名单收紧——文件正文、替换文本与凭据原值不入库，只保留目标路径、参数指纹与操作摘要。收口在这里而不是
 * 各个调用方，是因为物理写库点只此一处（{@code ToolExecutor}、{@code ToolInvocationFileChangeAuditSink}、 {@code
 * ToolInvocationEvidence}、{@code CliChannel} 四条来源一次覆盖）。
 */
public class JpaToolInvocationAuditor implements ToolInvocationAuditor {

  private static final Logger LOG = LoggerFactory.getLogger(JpaToolInvocationAuditor.class);

  private final ToolInvocationRepository repository;

  /** 048：无配置密钥的默认实例；装配层可用带密钥的脱敏器覆盖。 */
  private final ToolAuditArgumentMinimizer minimizer;

  public JpaToolInvocationAuditor(ToolInvocationRepository repository) {
    this(repository, new ToolAuditArgumentMinimizer());
  }

  /**
   * 048 装配入口：带脱敏器的最小化器，使「保留字段值里的秘密」也能被擦掉。
   *
   * @param repository 审计仓库
   * @param minimizer 参数最小化器；{@code null} 时用无配置密钥的默认实例
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：repository 与 minimizer 都是注入的协作者，本类不返回它们、也不暴露其内部集合。")
  public JpaToolInvocationAuditor(
      ToolInvocationRepository repository, ToolAuditArgumentMinimizer minimizer) {
    this.repository = repository;
    this.minimizer = minimizer == null ? new ToolAuditArgumentMinimizer() : minimizer;
  }

  /** 装配便利：用现成的脱敏器构造最小化器（与容器里唯一的 {@link SensitiveDataSanitizer} 同源）。 */
  public static JpaToolInvocationAuditor withSanitizer(
      ToolInvocationRepository repository, SensitiveDataSanitizer sanitizer) {
    return new JpaToolInvocationAuditor(repository, new ToolAuditArgumentMinimizer(sanitizer));
  }

  @Override
  public void record(
      String sessionId,
      String toolName,
      String inputJson,
      String resultJson,
      boolean success,
      String errorMessage,
      long durationMs) {
    String runId = RunContext.currentRunId();
    save(
        sessionId,
        runId,
        null,
        runId == null ? null : ToolExecutionMode.REAL,
        toolName,
        inputJson,
        resultJson,
        success,
        errorMessage,
        durationMs);
  }

  @Override
  public void record(ToolInvocationAuditEntry entry) {
    String runId = entry.runId() != null ? entry.runId() : RunContext.currentRunId();
    save(
        entry.sessionId(),
        runId,
        entry.toolCallId(),
        entry.executionMode() == null ? ToolExecutionMode.REAL : entry.executionMode(),
        entry.toolName(),
        entry.inputJson(),
        entry.resultJson(),
        entry.success(),
        entry.errorMessage(),
        entry.durationMs());
  }

  @Override
  public void record(
      String sessionId,
      String runId,
      String toolCallId,
      String toolName,
      String inputJson,
      String resultJson,
      boolean success,
      String errorMessage,
      ToolExecutionMode executionMode,
      long durationMs) {
    save(
        sessionId,
        runId != null ? runId : RunContext.currentRunId(),
        toolCallId,
        executionMode == null ? ToolExecutionMode.REAL : executionMode,
        toolName,
        inputJson,
        resultJson,
        success,
        errorMessage,
        durationMs);
  }

  private void save(
      String sessionId,
      String runId,
      String toolCallId,
      ToolExecutionMode executionMode,
      String toolName,
      String inputJson,
      String resultJson,
      boolean success,
      String errorMessage,
      long durationMs) {
    ToolInvocation invocation = new ToolInvocation();
    invocation.setSessionId(sessionId);
    invocation.setRunId(runId);
    invocation.setToolCallId(toolCallId);
    if (executionMode != null) {
      invocation.setExecutionMode(executionMode.name());
    }
    invocation.setToolName(toolName);
    // 048：入库前按工具白名单最小化。null 入参保持 null（不补 {}、不造假摘要），fail-closed 到「什么都没有」。
    invocation.setInputJson(minimizer.minimize(toolName, inputJson));
    invocation.setResultJson(resultJson);
    invocation.setSuccess(success);
    invocation.setErrorMessage(errorMessage);
    invocation.setDurationMs(durationMs);
    invocation.setTraceId(TraceContext.traceId());
    try {
      repository.save(invocation);
    } catch (RuntimeException e) {
      LOG.error(
          "tool_invocations 审计写入失败：sessionId={} toolName={} error={}",
          safe(sessionId),
          safe(toolName),
          safe(e.getMessage()));
      throw new IllegalStateException("tool_invocations 审计写入失败", e);
    }
  }

  /** CRLF 净化（保持 replaceAll 字面形态，findsecbugs 只认这种写法）。 */
  private static String safe(String value) {
    return (value == null) ? null : value.replaceAll("[\r\n]", "_");
  }
}
