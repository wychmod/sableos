package com.sableos.core.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.run.CancellationToken;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunEvent;
import com.sableos.core.run.RunEventType;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.SingleRunService;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * 045：{@code ToolExecutor} 在真实执行期间安装 / 恢复 {@link ToolOutputContext}。
 *
 * <p>「没有运行事件口就零发布」这条判据由执行器这一处决定：工具里只读 {@link ToolOutputContext#current()}， 不自己猜。这里三条用例分别钉住「有 sink
 * 时安装」「无 RunContext 时不安装」「执行完恢复原值」。
 */
@ExtendWith(MockitoExtension.class)
class ToolExecutorOutputContextTest {

  private static final String SESSION_ID = "s-1";

  @Mock ToolCatalog toolCatalog;

  @Mock ToolInvocationAuditor auditor;

  @Test
  @DisplayName("有 RunContext + sink：执行期间发布口可用，且能发 TOOL_OUTPUT")
  void installsPublisherDuringExecution() {
    List<RunEvent> events = new CopyOnWriteArrayList<>();
    AtomicReference<ToolOutputPublisher> observed = new AtomicReference<>();
    SableTool probe = capturingTool(observed, "probe");
    when(toolCatalog.find("probe")).thenReturn(probe);

    try (RunContext.Scope ignored = RunContext.open(context(events))) {
      new ToolExecutor(toolCatalog, auditor)
          .execute(SESSION_ID, new ToolCallRequest("call-1", "probe", "{}"));
    }

    assertThat(observed.get()).as("有 sink 时必须装上发布口").isNotNull();
    assertThat(events)
        .anySatisfy(event -> assertThat(event.type()).isEqualTo(RunEventType.TOOL_OUTPUT));
  }

  @Test
  @DisplayName("无 RunContext：执行期间发布口为 null（单测直调 / 非运行入口零发布）")
  void absentWithoutRunContext() {
    AtomicReference<ToolOutputPublisher> observed = new AtomicReference<>();
    when(toolCatalog.find("probe")).thenReturn(capturingTool(observed, "probe"));

    new ToolExecutor(toolCatalog, auditor)
        .execute(SESSION_ID, new ToolCallRequest("call-1", "probe", "{}"));

    assertThat(observed.get()).isNull();
  }

  @Test
  @DisplayName("执行完恢复线程原值：不把发布口泄漏给下一个工具")
  void restoresPreviousPublisher() {
    AtomicReference<ToolOutputPublisher> observed = new AtomicReference<>();
    when(toolCatalog.find("probe")).thenReturn(capturingTool(observed, "probe"));
    ToolOutputPublisher outer = (stream, seq, text, truncated) -> {};
    List<RunEvent> events = new CopyOnWriteArrayList<>();

    try (ToolOutputContext.Scope ignored = ToolOutputContext.open(outer);
        RunContext.Scope runScope = RunContext.open(context(events))) {
      new ToolExecutor(toolCatalog, auditor)
          .execute(SESSION_ID, new ToolCallRequest("call-1", "probe", "{}"));
      assertThat(ToolOutputContext.current()).as("外层发布口必须被恢复，而不是清空").isSameAs(outer);
    }
  }

  private static SableTool capturingTool(
      AtomicReference<ToolOutputPublisher> observed, String name) {
    return new SableTool() {
      @Override
      public String getName() {
        return name;
      }

      @Override
      public String getDescription() {
        return "记录执行期间的发布口";
      }

      @Override
      public String getInputSchema() {
        return "{\"type\":\"object\"}";
      }

      @Override
      public ToolResult execute(JsonNode input) {
        ToolOutputPublisher publisher = ToolOutputContext.current();
        observed.set(publisher);
        if (publisher != null) {
          publisher.publish(ToolOutputStream.STDOUT, 1L, "probe-line\n", false);
        }
        return ToolResult.success("ok");
      }
    };
  }

  private static RunContext context(List<RunEvent> events) {
    return new RunContext(
        "run-1",
        null,
        SESSION_ID,
        SingleRunService.ENTRY_POINT,
        RunMode.NORMAL,
        Instant.now().plusSeconds(60),
        new CancellationToken(),
        (type, payload) -> {
          events.add(
              new RunEvent(
                  "evt-" + events.size(),
                  "run-1",
                  SESSION_ID,
                  "trace-1",
                  events.size() + 1L,
                  type,
                  Instant.now(),
                  payload));
          return null;
        });
  }
}
