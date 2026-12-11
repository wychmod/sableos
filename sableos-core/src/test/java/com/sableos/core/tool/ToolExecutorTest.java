package com.sableos.core.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.sableos.core.interaction.InteractionPolicy;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileContext;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.run.CancellationToken;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunEventSink;
import com.sableos.core.run.RunEventType;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.SingleRunService;
import com.sableos.core.run.UnattendedInteractionException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * 工具执行验收（FR-008/FR-009/FR-010）：按名解析 → 解析入参 → 执行 → 成败两态写审计；任何路径都返回结果、绝不向上抛。
 *
 * <p>白名单校验位（24 节）与 Sandbox 规则不在本节，只留调用位。
 */
@ExtendWith(MockitoExtension.class)
class ToolExecutorTest {

  private static final String SESSION_ID = "s-1";

  @Mock ToolCatalog toolCatalog;

  @Mock ToolInvocationAuditor auditor;

  private ToolExecutor executor() {
    return new ToolExecutor(toolCatalog, auditor);
  }

  @Test
  @DisplayName("执行期间置入当前 Agent 上下文，执行后清除（per-agent 记忆的前提）")
  void execute_exposesAgentContextDuringCall() {
    java.util.concurrent.atomic.AtomicReference<String> seen =
        new java.util.concurrent.atomic.AtomicReference<>();
    SableTool probe =
        new SableTool() {
          @Override
          public String getName() {
            return "probe";
          }

          @Override
          public String getDescription() {
            return "读取当前 Agent 上下文";
          }

          @Override
          public String getInputSchema() {
            return "{\"type\":\"object\"}";
          }

          @Override
          public ToolResult execute(com.fasterxml.jackson.databind.JsonNode input) {
            seen.set(com.sableos.core.agent.ToolExecutionContext.agentName());
            return ToolResult.success("ok");
          }
        };
    when(toolCatalog.find("probe")).thenReturn(probe);

    Profile profile =
        new Profile(
            "weather-daily",
            null,
            null,
            new Profile.ProviderRef("mock", "mock-model", null),
            java.util.List.of(),
            java.util.List.of(),
            java.util.List.of(),
            java.util.List.of(),
            java.util.List.of(),
            new Profile.Settings(null, null));
    ProfileContext.set(profile);
    try {
      executor().execute(SESSION_ID, new ToolCallRequest("c-1", "probe", "{}"));
    } finally {
      ProfileContext.clear();
    }

    assertThat(seen.get()).isEqualTo("weather-daily");
    // 执行完毕即清除：线程复用时不会串到下一个 Agent
    assertThat(com.sableos.core.agent.ToolExecutionContext.agentName()).isNull();
  }

  @Test
  @DisplayName("044：执行期间可读到当前 toolCallId，执行后立即清除（read_file 结果按调用绑定版本）")
  void execute_exposesToolCallIdDuringCall() {
    java.util.concurrent.atomic.AtomicReference<String> seen =
        new java.util.concurrent.atomic.AtomicReference<>();
    SableTool probe =
        new SableTool() {
          @Override
          public String getName() {
            return "probe";
          }

          @Override
          public String getDescription() {
            return "读取当前工具调用标识";
          }

          @Override
          public String getInputSchema() {
            return "{\"type\":\"object\"}";
          }

          @Override
          public ToolResult execute(com.fasterxml.jackson.databind.JsonNode input) {
            seen.set(ToolInvocationContext.currentToolCallId());
            return ToolResult.success("ok");
          }
        };
    when(toolCatalog.find("probe")).thenReturn(probe);

    executor().execute(SESSION_ID, new ToolCallRequest("call-044", "probe", "{}"));

    assertThat(seen.get()).isEqualTo("call-044");
    assertThat(ToolInvocationContext.currentToolCallId()).isNull();
  }

  @Test
  @DisplayName("N-8：嵌套执行时内层退出后恢复外层的 toolCallId（不是清空）")
  void execute_nestedCall_restoresOuterToolCallId() {
    java.util.List<String> innerSeen = new java.util.ArrayList<>();
    java.util.concurrent.atomic.AtomicReference<String> outerAfterInner =
        new java.util.concurrent.atomic.AtomicReference<>();

    ToolExecutor nested = executor();
    SableTool inner =
        new SableTool() {
          @Override
          public String getName() {
            return "inner";
          }

          @Override
          public String getDescription() {
            return "内层工具";
          }

          @Override
          public String getInputSchema() {
            return "{\"type\":\"object\"}";
          }

          @Override
          public ToolResult execute(com.fasterxml.jackson.databind.JsonNode input) {
            innerSeen.add(ToolInvocationContext.currentToolCallId());
            return ToolResult.success("inner-ok");
          }
        };
    SableTool outer =
        new SableTool() {
          @Override
          public String getName() {
            return "outer";
          }

          @Override
          public String getDescription() {
            return "外层工具在同一条线程上再进一次执行器";
          }

          @Override
          public String getInputSchema() {
            return "{\"type\":\"object\"}";
          }

          @Override
          public ToolResult execute(com.fasterxml.jackson.databind.JsonNode input) {
            nested.execute(SESSION_ID, new ToolCallRequest("call-inner", "inner", "{}"));
            // 内层已退出：这里必须还是外层的标识，否则后续结果会丢版本绑定。
            outerAfterInner.set(ToolInvocationContext.currentToolCallId());
            return ToolResult.success("outer-ok");
          }
        };
    when(toolCatalog.find("outer")).thenReturn(outer);
    when(toolCatalog.find("inner")).thenReturn(inner);

    nested.execute(SESSION_ID, new ToolCallRequest("call-outer", "outer", "{}"));

    assertThat(innerSeen).containsExactly("call-inner");
    assertThat(outerAfterInner.get()).isEqualTo("call-outer");
    // 最外层退出后仍要清空：线程复用时不得串到下一个调用。
    assertThat(ToolInvocationContext.currentToolCallId()).isNull();
  }

  @Test
  @DisplayName("工具成功写审计 success=true（结果内容落 resultJson）")
  void execute_success_auditsSuccessTrue() {
    StubTool tool = new StubTool("http_get", ToolResult.success("{\"temp\":20}"), null);
    when(toolCatalog.find("http_get")).thenReturn(tool);

    ToolResult result =
        executor().execute(SESSION_ID, new ToolCallRequest("c-1", "http_get", "{\"city\":\"bj\"}"));

    assertThat(result.success()).isTrue();
    assertThat(result.content()).isEqualTo("{\"temp\":20}");
    ToolInvocationAuditEntry entry = captureEntry();
    assertThat(entry.sessionId()).isEqualTo(SESSION_ID);
    assertThat(entry.runId()).isNull();
    assertThat(entry.toolCallId()).isEqualTo("c-1");
    assertThat(entry.executionMode()).isEqualTo(ToolExecutionMode.REAL);
    assertThat(entry.toolName()).isEqualTo("http_get");
    assertThat(entry.inputJson()).isEqualTo("{\"city\":\"bj\"}");
    assertThat(entry.resultJson()).isEqualTo("{\"temp\":20}");
    assertThat(entry.success()).isTrue();
    assertThat(entry.errorMessage()).isNull();
  }

  @Test
  @DisplayName("工具失败写审计 success=false 带原因且异常不吞")
  void execute_toolThrows_auditsFailureWithReason() {
    StubTool tool = new StubTool("http_get", null, new IllegalStateException("boom"));
    when(toolCatalog.find("http_get")).thenReturn(tool);

    ToolResult result =
        executor().execute(SESSION_ID, new ToolCallRequest("c-1", "http_get", "{}"));

    assertThat(result.success()).isFalse();
    assertThat(result.errorMessage()).contains("boom");
    ToolInvocationAuditEntry entry = captureEntry();
    assertThat(entry.toolName()).isEqualTo("http_get");
    assertThat(entry.inputJson()).isEqualTo("{}");
    assertThat(entry.resultJson()).isNull();
    assertThat(entry.success()).isFalse();
    assertThat(entry.errorMessage()).contains("boom");
    assertThat(entry.executionMode()).isEqualTo(ToolExecutionMode.REAL);
  }

  @Test
  @DisplayName("未注册工具名按失败处理、不抛异常（FR-008）；035 起落 NOT_EXECUTED 而非 REAL")
  void execute_unknownToolName_failsWithoutThrowing() {
    when(toolCatalog.find("nope")).thenReturn(null);

    ToolResult result = executor().execute(SESSION_ID, new ToolCallRequest("c-1", "nope", "{}"));

    assertThat(result.success()).isFalse();
    assertThat(result.errorMessage()).contains("nope");
    ToolInvocationAuditEntry entry = captureEntry();
    assertThat(entry.toolName()).isEqualTo("nope");
    assertThat(entry.success()).isFalse();
    assertThat(entry.errorMessage()).contains("nope");
    // 035 FR-006：工具不存在没有进入 execute()，不能记作实际执行。
    assertThat(entry.executionMode()).isEqualTo(ToolExecutionMode.NOT_EXECUTED);
  }

  @Test
  @DisplayName("入参非法 JSON 返回可重试失败并落审计")
  void execute_invalidJson_returnsRetryableFailure() {
    when(toolCatalog.find("http_get"))
        .thenReturn(new StubTool("http_get", ToolResult.success("unused"), null));

    ToolResult result =
        executor().execute(SESSION_ID, new ToolCallRequest("c-1", "http_get", "{not-json"));

    assertThat(result.success()).isFalse();
    assertThat(result.retryable()).isTrue();
    ToolInvocationAuditEntry entry = captureEntry();
    assertThat(entry.inputJson()).isEqualTo("{not-json");
    assertThat(entry.success()).isFalse();
    assertThat(entry.errorMessage()).contains("解析失败");
    // 035 FR-006：参数校验失败提前返回，未进入 execute()。
    assertThat(entry.executionMode()).isEqualTo(ToolExecutionMode.NOT_EXECUTED);
  }

  @Test
  @DisplayName("入参为空视为空对象，不算解析失败")
  void execute_blankArguments_treatedAsEmptyObject() {
    StubTool tool = new StubTool("http_get", ToolResult.success("ok"), null);
    when(toolCatalog.find("http_get")).thenReturn(tool);

    ToolResult result =
        executor().execute(SESSION_ID, new ToolCallRequest("c-1", "http_get", "  "));

    assertThat(result.success()).isTrue();
    assertThat(tool.lastInput()).isNotNull();
    assertThat(tool.lastInput().isObject()).isTrue();
    assertThat(tool.lastInput().isEmpty()).isTrue();
  }

  @Test
  @DisplayName("合法 JSON 解析后传给工具")
  void execute_validJson_passesParsedInputToTool() {
    StubTool tool = new StubTool("http_get", ToolResult.success("ok"), null);
    when(toolCatalog.find("http_get")).thenReturn(tool);

    ToolResult result =
        executor().execute(SESSION_ID, new ToolCallRequest("c-1", "http_get", "{\"city\":\"bj\"}"));

    assertThat(result.success()).isTrue();
    assertThat(tool.lastInput().get("city").asText()).isEqualTo("bj");
  }

  @Test
  @DisplayName("无人值守 ask_user 只发一对 TOOL_STARTED/TOOL_FINISHED 并保留 DENIED 审计")
  void unattendedAskUserEmitsSingleStartFinishPair() {
    StubTool tool = new StubTool("ask_user", ToolResult.success("unused"), null);
    when(toolCatalog.find("ask_user")).thenReturn(tool);
    List<RunEventType> emitted = new ArrayList<>();

    try (RunContext.Scope ignored = RunContext.open(unattendedContext(emitted))) {
      assertThatThrownBy(
              () ->
                  executor()
                      .execute(
                          SESSION_ID,
                          new ToolCallRequest("c-1", "ask_user", "{\"prompt\":\"continue?\"}")))
          .isInstanceOf(UnattendedInteractionException.class);
    }

    assertThat(emitted).containsExactly(RunEventType.TOOL_STARTED, RunEventType.TOOL_FINISHED);
    ToolInvocationAuditEntry entry = captureEntry();
    assertThat(entry.toolCallId()).isEqualTo("c-1");
    assertThat(entry.executionMode()).isEqualTo(ToolExecutionMode.DENIED);
  }

  @Test
  @DisplayName("无人值守审批工具只发一对 TOOL_STARTED/TOOL_FINISHED 并保留 DENIED 审计")
  void unattendedApprovalToolEmitsSingleStartFinishPair() {
    StubTool tool = new StubTool("http_post", ToolResult.success("unused"), null);
    when(toolCatalog.find("http_post")).thenReturn(tool);
    ToolExecutor executor =
        new ToolExecutor(
            toolCatalog,
            auditor,
            null,
            null,
            new InteractionPolicy(Set.of("http_post"), Set.of("ADMIN"), true),
            null,
            null,
            null,
            Clock.systemUTC());
    List<RunEventType> emitted = new ArrayList<>();

    try (RunContext.Scope ignored = RunContext.open(unattendedContext(emitted))) {
      assertThatThrownBy(
              () ->
                  executor.execute(
                      SESSION_ID, new ToolCallRequest("c-2", "http_post", "{\"url\":\"x\"}")))
          .isInstanceOf(UnattendedInteractionException.class);
    }

    assertThat(emitted).containsExactly(RunEventType.TOOL_STARTED, RunEventType.TOOL_FINISHED);
    ToolInvocationAuditEntry entry = captureEntry();
    assertThat(entry.toolCallId()).isEqualTo("c-2");
    assertThat(entry.executionMode()).isEqualTo(ToolExecutionMode.DENIED);
  }

  private static RunContext unattendedContext(List<RunEventType> emitted) {
    RunEventSink sink =
        (type, payload) -> {
          emitted.add(type);
          return null;
        };
    return new RunContext(
        "run-1",
        null,
        SESSION_ID,
        SingleRunService.ENTRY_POINT,
        RunMode.NORMAL,
        Instant.now().plusSeconds(60),
        new CancellationToken(),
        sink);
  }

  /** 捕获本用例写入的审计条目（021 起执行器统一走十参 record）。 */
  private ToolInvocationAuditEntry captureEntry() {
    org.mockito.ArgumentCaptor<ToolInvocationAuditEntry> captor =
        org.mockito.ArgumentCaptor.forClass(ToolInvocationAuditEntry.class);
    verify(auditor).record(captor.capture());
    return captor.getValue();
  }

  /** 可编程测试替身：记录最后一次入参，按需返回结果或抛异常。 */
  private static final class StubTool implements SableTool {

    private final String name;
    private final ToolResult result;
    private final RuntimeException failure;
    private JsonNode lastInput;

    private StubTool(String name, ToolResult result, RuntimeException failure) {
      this.name = name;
      this.result = result;
      this.failure = failure;
    }

    @Override
    public String getName() {
      return name;
    }

    @Override
    public String getDescription() {
      return "测试工具";
    }

    @Override
    public String getInputSchema() {
      return "{\"type\":\"object\"}";
    }

    @Override
    public ToolResult execute(JsonNode input) {
      this.lastInput = input;
      if (failure != null) {
        throw failure;
      }
      return result;
    }

    private JsonNode lastInput() {
      return lastInput;
    }
  }
}
