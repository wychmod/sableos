package com.sableos.core.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.sableos.core.filechange.InMemoryTaskWorkspaceStore;
import com.sableos.core.filechange.TaskWorkspace;
import com.sableos.core.filechange.TaskWorkspaceContext;
import com.sableos.core.filechange.TaskWorkspaceStatus;
import com.sableos.core.filechange.TaskWorkspaceType;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.run.RunContext;
import java.nio.file.Path;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 025 / FR-006 生产绑定：工具执行期必须按当前运行装上活动任务工作区，否则目录隔离在生产上不成立。
 *
 * <p>这里验的是 {@link ToolExecutor} 的真实装配路径（不是 {@code TaskWorkspaceContext.open} 的手工调用）。
 */
class ToolExecutorTaskWorkspaceTest {

  private static final String SESSION_ID = "web:lead:agent";
  private static final String RUN_ID = "run-025";
  private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

  private static TaskWorkspace workspace(String workspaceId, String runId) {
    return new TaskWorkspace(
        workspaceId,
        null,
        runId,
        SESSION_ID,
        "lead",
        TaskWorkspaceType.DIRECTORY,
        Path.of("/tmp/sableos/" + workspaceId),
        null,
        null,
        null,
        TaskWorkspaceStatus.ACTIVE,
        null,
        null,
        NOW,
        NOW,
        null);
  }

  private static SableTool probeTool(AtomicReference<String> seen) {
    return new SableTool() {
      @Override
      public String getName() {
        return "probe";
      }

      @Override
      public String getDescription() {
        return "读取当前任务工作区上下文";
      }

      @Override
      public String getInputSchema() {
        return "{\"type\":\"object\"}";
      }

      @Override
      public ToolResult execute(JsonNode input) {
        TaskWorkspace current = TaskWorkspaceContext.current();
        seen.set(current == null ? null : current.workspaceId());
        return ToolResult.success("ok");
      }
    };
  }

  private static ToolExecutor executor(
      ToolCatalog catalog, InMemoryTaskWorkspaceStore workspaceStore) {
    return new ToolExecutor(
        catalog,
        mock(ToolInvocationAuditor.class),
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        workspaceStore);
  }

  private static RunContext.Scope openRun(String runId) {
    return RunContext.open(new RunContext(runId, null, SESSION_ID, "web", null, null, null, null));
  }

  @Test
  @DisplayName("FR-006：运行绑定了活动工作区时，工具执行期必须看到该工作区，执行后恢复原值")
  void toolSeesWorkspaceBoundToCurrentRun() {
    ToolCatalog catalog = mock(ToolCatalog.class);
    AtomicReference<String> seen = new AtomicReference<>();
    when(catalog.find("probe")).thenReturn(probeTool(seen));
    InMemoryTaskWorkspaceStore store = new InMemoryTaskWorkspaceStore();
    store.insert(workspace("ws-task-a", RUN_ID));
    ToolExecutor executor = executor(catalog, store);

    try (RunContext.Scope ignored = openRun(RUN_ID)) {
      executor.execute(SESSION_ID, new ToolCallRequest("c-1", "probe", "{}"));
    }

    assertThat(seen.get()).isEqualTo("ws-task-a");
    assertThat(TaskWorkspaceContext.current()).isNull();
  }

  @Test
  @DisplayName("FR-006：运行没有绑定工作区时不收紧（沙箱边界照旧），上下文保持为空")
  void toolSeesNoWorkspaceWhenRunHasNone() {
    ToolCatalog catalog = mock(ToolCatalog.class);
    AtomicReference<String> seen = new AtomicReference<>("sentinel");
    when(catalog.find("probe")).thenReturn(probeTool(seen));
    ToolExecutor executor = executor(catalog, new InMemoryTaskWorkspaceStore());

    try (RunContext.Scope ignored = openRun("run-other")) {
      executor.execute(SESSION_ID, new ToolCallRequest("c-1", "probe", "{}"));
    }

    assertThat(seen.get()).isNull();
  }

  @Test
  @DisplayName("FR-006：外层已绑定的工作区不被覆盖（并行派发 / 子运行经快照传播进来的绑定优先）")
  void outerBindingIsNotOverridden() {
    ToolCatalog catalog = mock(ToolCatalog.class);
    AtomicReference<String> seen = new AtomicReference<>();
    when(catalog.find("probe")).thenReturn(probeTool(seen));
    InMemoryTaskWorkspaceStore store = new InMemoryTaskWorkspaceStore();
    store.insert(workspace("ws-task-a", RUN_ID));
    ToolExecutor executor = executor(catalog, store);

    try (RunContext.Scope ignored = openRun(RUN_ID);
        TaskWorkspaceContext.Scope outer =
            TaskWorkspaceContext.open(workspace("ws-outer", RUN_ID))) {
      executor.execute(SESSION_ID, new ToolCallRequest("c-1", "probe", "{}"));
      assertThat(TaskWorkspaceContext.current().workspaceId()).isEqualTo("ws-outer");
    }

    assertThat(seen.get()).isEqualTo("ws-outer");
    assertThat(TaskWorkspaceContext.current()).isNull();
  }
}
