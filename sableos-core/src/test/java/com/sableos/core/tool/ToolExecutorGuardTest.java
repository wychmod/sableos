package com.sableos.core.tool;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.sableos.core.provider.ToolCallRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/**
 * 043 US3：参数级前置守卫接在 {@link ToolExecutor} 的管道里。
 *
 * <p>钉住三件事：① 守卫拒绝时工具 {@code execute()} 零调用；② 审计落 {@code DENIED} 而不是 {@code REAL}； ③
 * 守卫放行时既有执行语义完全不变（守卫只是多一道否决权，不放宽任何结论）。
 */
class ToolExecutorGuardTest {

  private static final String SESSION_ID = "s-1";
  private static final String TOOL = "shell";

  @Test
  @DisplayName("守卫拒绝_工具零执行、审计 DENIED、原因原样进结果")
  void guardDenial_skipsExecutionAndAuditsDenied() {
    CountingTool tool = new CountingTool();
    ToolCatalogStub catalog = new ToolCatalogStub(tool);
    RecordingAuditor auditor = new RecordingAuditor();
    ToolPreExecutionGuard guard =
        (name, argumentsJson) ->
            TOOL.equals(name)
                ? ToolPreExecutionGuard.Decision.deny(
                    "[DENIED:ARGUMENT_POLICY] 参数策略拒绝：git 子命令未获准 push")
                : ToolPreExecutionGuard.Decision.allow();

    ToolExecutor executor = executor(catalog, auditor, guard);
    ToolResult result =
        executor.execute(
            SESSION_ID,
            new ToolCallRequest("c-1", TOOL, "{\"executable\":\"git\",\"arguments\":[\"push\"]}"));

    assertThat(result.success()).isFalse();
    assertThat(result.retryable()).isFalse();
    assertThat(result.errorMessage()).contains("[DENIED:ARGUMENT_POLICY]").contains("push");
    assertThat(tool.executions()).as("守卫拒绝时工具 execute() 必须零调用").isZero();

    assertThat(auditor.entries).hasSize(1);
    ToolInvocationAuditEntry entry = auditor.entries.get(0);
    assertThat(entry.executionMode()).isEqualTo(ToolExecutionMode.DENIED);
    assertThat(entry.success()).isFalse();
    assertThat(entry.errorMessage()).contains("[DENIED:ARGUMENT_POLICY]");
    assertThat(entry.resultJson()).as("失败审计不落结果体").isNull();
  }

  @Test
  @DisplayName("守卫放行_按既有路径执行并落 REAL 审计")
  void guardAllow_executesNormally() {
    CountingTool tool = new CountingTool();
    RecordingAuditor auditor = new RecordingAuditor();
    ToolExecutor executor =
        executor(
            new ToolCatalogStub(tool),
            auditor,
            (name, argumentsJson) -> ToolPreExecutionGuard.Decision.allow());

    ToolResult result =
        executor.execute(SESSION_ID, new ToolCallRequest("c-1", TOOL, "{\"executable\":\"git\"}"));

    assertThat(result.success()).isTrue();
    assertThat(tool.executions()).isEqualTo(1);
    assertThat(auditor.entries).hasSize(1);
    assertThat(auditor.entries.get(0).executionMode()).isEqualTo(ToolExecutionMode.REAL);
  }

  @Test
  @DisplayName("无守卫_行为与 043 之前逐项等价")
  void withoutGuard_behaviourUnchanged() {
    CountingTool tool = new CountingTool();
    RecordingAuditor auditor = new RecordingAuditor();
    ToolExecutor executor = executor(new ToolCatalogStub(tool), auditor, null);

    ToolResult result =
        executor.execute(SESSION_ID, new ToolCallRequest("c-1", TOOL, "{\"executable\":\"git\"}"));

    assertThat(result.success()).isTrue();
    assertThat(tool.executions()).isEqualTo(1);
    assertThat(auditor.entries.get(0).executionMode()).isEqualTo(ToolExecutionMode.REAL);
  }

  @Test
  @DisplayName("守卫自身抛异常_按 fail-closed 拒绝而非放行")
  void guardFailure_failsClosed() {
    CountingTool tool = new CountingTool();
    RecordingAuditor auditor = new RecordingAuditor();
    ToolPreExecutionGuard guard =
        (name, argumentsJson) -> {
          throw new IllegalStateException("策略快照读取失败");
        };

    ToolResult result =
        executor(new ToolCatalogStub(tool), auditor, guard)
            .execute(SESSION_ID, new ToolCallRequest("c-1", TOOL, "{}"));

    assertThat(result.success()).isFalse();
    assertThat(result.errorMessage()).contains("[DENIED:GUARD_ERROR]");
    assertThat(tool.executions()).isZero();
    assertThat(auditor.entries.get(0).executionMode()).isEqualTo(ToolExecutionMode.DENIED);
  }

  @Test
  @DisplayName("N-2：守卫异常必须留 WARN，带异常类型与净化后的 message，且不含参数原文")
  void guardFailure_warnsWithTypeAndSanitizedMessage() {
    CountingTool tool = new CountingTool();
    RecordingAuditor auditor = new RecordingAuditor();
    // 换行与凭据形态都塞进 message：日志里换行必须被净化成 "_"，凭据原文只应出现在「参数」里，不该被日志带出。
    ToolPreExecutionGuard guard =
        (name, argumentsJson) -> {
          throw new IllegalArgumentException("策略读取失败\n第二行 sk-live-SHOULD_NOT_LEAK");
        };

    ListAppender<ILoggingEvent> appender = attachWarnAppender();
    try {
      executor(new ToolCatalogStub(tool), auditor, guard)
          .execute(
              SESSION_ID,
              new ToolCallRequest(
                  "c-1",
                  TOOL,
                  "{\"executable\":\"git\",\"arguments\":[\"--token=ARG_SECRET_VALUE\"]}"));
    } finally {
      detachWarnAppender(appender);
    }

    List<String> warned =
        appender.list.stream()
            .filter(e -> e.getLevel() == Level.WARN)
            .map(ILoggingEvent::getFormattedMessage)
            // 同一路径还会记一条「工具调用失败」的收尾日志；只取守卫异常这一条。
            .filter(message -> message.contains("守卫异常"))
            .toList();
    assertThat(warned).as("守卫异常不得静默").isNotEmpty();
    String line = warned.get(warned.size() - 1);
    // 异常类型：定位「哪一类守卫实现挂了」。
    assertThat(line).contains("IllegalArgumentException");
    // message 保留可读内容，但换行被净化（不拆分日志行）。
    assertThat(line).contains("策略读取失败_第二行");
    assertThat(line).doesNotContain("\n");
    // 本用例要守的是「不把参数原文带进日志」：argv 里的凭据不因守卫异常被顺路打出去。
    assertThat(line).doesNotContain("ARG_SECRET_VALUE");
  }

  private static ListAppender<ILoggingEvent> attachWarnAppender() {
    Logger logger = (Logger) LoggerFactory.getLogger(ToolExecutor.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    return appender;
  }

  private static void detachWarnAppender(ListAppender<ILoggingEvent> appender) {
    Logger logger = (Logger) LoggerFactory.getLogger(ToolExecutor.class);
    logger.detachAppender(appender);
    appender.stop();
  }

  // ---------- 夹具 ----------

  private static ToolExecutor executor(
      ToolCatalog catalog, ToolInvocationAuditor auditor, ToolPreExecutionGuard guard) {
    return new ToolExecutor(
        catalog, auditor, null, null, null, null, null, null, null, null, null, null, null, guard);
  }

  /** 只实现 {@code find} 的最简目录；{@code toolsFor} 不参与本类路径。 */
  private static final class ToolCatalogStub implements ToolCatalog {

    private final SableTool tool;

    ToolCatalogStub(SableTool tool) {
      this.tool = tool;
    }

    @Override
    public SableTool find(String name) {
      return TOOL.equals(name) ? tool : null;
    }

    @Override
    public List<SableTool> toolsFor(com.sableos.core.profile.Profile profile) {
      return List.of(tool);
    }
  }

  private static final class CountingTool implements SableTool {

    private final AtomicInteger executions = new AtomicInteger();

    @Override
    public String getName() {
      return TOOL;
    }

    @Override
    public String getDescription() {
      return "测试用 shell 替身";
    }

    @Override
    public String getInputSchema() {
      return "{\"type\":\"object\"}";
    }

    @Override
    public ToolResult execute(JsonNode input) {
      executions.incrementAndGet();
      return ToolResult.success("{\"exitCode\":0}");
    }

    int executions() {
      return executions.get();
    }
  }

  private static final class RecordingAuditor implements ToolInvocationAuditor {

    private final List<ToolInvocationAuditEntry> entries = new ArrayList<>();

    @Override
    public void record(
        String sessionId,
        String toolName,
        String inputJson,
        String resultJson,
        boolean success,
        String errorMessage,
        long durationMs) {
      throw new AssertionError("本测试只应走带执行模式的十参契约");
    }

    @Override
    public void record(ToolInvocationAuditEntry entry) {
      entries.add(entry);
    }
  }
}
