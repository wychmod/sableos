package com.sableos.tool.builtin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.delegation.DelegationConflictException;
import com.sableos.core.delegation.DelegationMode;
import com.sableos.core.delegation.DelegationRejectionReason;
import com.sableos.core.delegation.DelegationService;
import com.sableos.core.delegation.WorkOrder;
import com.sableos.core.delegation.WorkOrderOutcome;
import com.sableos.core.delegation.WorkOrderStatus;
import com.sableos.core.run.CancellationToken;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunMode;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 023：内置委派工具的边界（运行上下文、深度 1、入参校验、只读查询）。 */
class DelegationToolsTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

  private final DelegationService service = mock(DelegationService.class);
  private final DelegationTools tools = new DelegationTools(service);

  @Test
  @DisplayName("无运行上下文：拒绝执行，不触碰委派服务")
  void requiresRunContext() {
    assertThatThrownBy(() -> tools.delegateTask("t", "p", null, null, null, null))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("运行上下文");
    verify(service, never()).dispatch(any());
  }

  @Test
  @DisplayName("子运行内再委派：首版深度 1，直接拒绝")
  void childRunCannotDelegate() {
    try (RunContext.Scope ignored = RunContext.open(runContext("run-child", "run-parent"))) {
      assertThatThrownBy(() -> tools.delegateTask("t", "p", null, null, null, null))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("1 层子工单");
      verify(service, never()).dispatch(any());
    }
  }

  @Test
  @DisplayName("taskPrompt 为空：拒绝，不派发")
  void blankPromptRejected() {
    try (RunContext.Scope ignored = RunContext.open(runContext("run-parent", null))) {
      assertThatThrownBy(() -> tools.delegateTask("t", "  ", null, null, null, null))
          .isInstanceOf(IllegalArgumentException.class);
      verify(service, never()).dispatch(any());
    }
  }

  @Test
  @DisplayName("派工成功：返回只含引用 / 状态 / 摘要的 JSON，不含子会话历史")
  void delegateTaskReturnsReferenceOnlyJson() throws Exception {
    when(service.dispatch(any()))
        .thenReturn(new WorkOrderOutcome(order(WorkOrderStatus.COMPLETED), false, "子任务完成"));
    try (RunContext.Scope ignored = RunContext.open(runContext("run-parent", null))) {
      String json = tools.delegateTask("检索甲", "检索资料", "key-1", null, List.of("read_file"), null);
      JsonNode view = MAPPER.readTree(json);
      assertThat(view.path("workOrderId").asText()).isEqualTo("wo-1");
      assertThat(view.path("status").asText()).isEqualTo("COMPLETED");
      assertThat(view.path("childRunId").asText()).isEqualTo("run-child");
      assertThat(view.path("deduplicated").asBoolean()).isFalse();
      assertThat(view.path("summary").asText()).isEqualTo("子任务完成");
      assertThat(view.has("messages")).isFalse();
    }
  }

  @Test
  @DisplayName("委派被拒：原样抛出领域异常，由 Web 层映射 409 / 429")
  void rejectedDelegationPropagates() {
    when(service.dispatch(any()))
        .thenThrow(
            new DelegationConflictException(
                DelegationRejectionReason.QUOTA_EXCEEDED, "单父运行工单数量已达上限：1"));
    try (RunContext.Scope ignored = RunContext.open(runContext("run-parent", null))) {
      assertThatThrownBy(() -> tools.delegateTask("t", "p", "k", null, null, null))
          .isInstanceOf(DelegationConflictException.class);
    }
  }

  @Test
  @DisplayName("052 模型可见描述：写清子运行按结论 / 依据 / 未验证项回传，并提示先回查依据")
  void delegateTaskDescriptionDocumentsEvidenceContract() throws Exception {
    org.springframework.ai.tool.annotation.Tool annotation =
        DelegationTools.class
            .getMethod(
                "delegateTask",
                String.class,
                String.class,
                String.class,
                String.class,
                List.class,
                String.class)
            .getAnnotation(org.springframework.ai.tool.annotation.Tool.class);
    assertThat(annotation).isNotNull();
    assertThat(annotation.description())
        .contains("结论")
        .contains("依据")
        .contains("未验证项")
        .contains("路径:行号");
  }

  @Test
  @DisplayName("054 delegate_task 续派参数：sourceWorkOrderId 原样进入派工请求")
  void delegateTaskPassesSourceWorkOrderId() {
    when(service.dispatch(any()))
        .thenReturn(new WorkOrderOutcome(order(WorkOrderStatus.COMPLETED), false, "续派完成"));
    try (RunContext.Scope ignored = RunContext.open(runContext("run-parent", null))) {
      tools.delegateTask("追问", "再查", "k-2", null, null, "wo-prev");

      org.mockito.ArgumentCaptor<com.sableos.core.delegation.WorkOrderRequest> captor =
          org.mockito.ArgumentCaptor.forClass(com.sableos.core.delegation.WorkOrderRequest.class);
      verify(service).dispatch(captor.capture());
      assertThat(captor.getValue().sourceWorkOrderId()).isEqualTo("wo-prev");
      assertThat(captor.getValue().isContinuation()).isTrue();
    }
  }

  @Test
  @DisplayName("054 delegate_task 模型可见描述：写清续派用法与「仅同一主会话的已完成只读工单」")
  void delegateTaskDescriptionDocumentsContinuation() throws Exception {
    org.springframework.ai.tool.annotation.Tool annotation =
        DelegationTools.class
            .getMethod(
                "delegateTask",
                String.class,
                String.class,
                String.class,
                String.class,
                List.class,
                String.class)
            .getAnnotation(org.springframework.ai.tool.annotation.Tool.class);
    assertThat(annotation).isNotNull();
    assertThat(annotation.description())
        .contains("sourceWorkOrderId")
        .contains("同一子会话上追加")
        .contains("已完成");
  }

  @Test
  @DisplayName("query_work_order：只读查询，空标识拒绝")
  void queryWorkOrderIsReadOnly() throws Exception {
    when(service.getWorkOrder(any(), anyString())).thenReturn(order(WorkOrderStatus.RUNNING));
    try (RunContext.Scope ignored = RunContext.open(runContext("run-parent", null))) {
      assertThatThrownBy(() -> tools.queryWorkOrder(" "))
          .isInstanceOf(IllegalArgumentException.class);
      JsonNode view = MAPPER.readTree(tools.queryWorkOrder("wo-1"));
      assertThat(view.path("status").asText()).isEqualTo("RUNNING");
      assertThat(view.path("grantedTools").get(0).asText()).isEqualTo("grep");
    }
  }

  private static RunContext runContext(String runId, String parentRunId) {
    return new RunContext(
        runId,
        parentRunId,
        "web:u:agent",
        "web_stream",
        RunMode.NORMAL,
        NOW.plusSeconds(60),
        new CancellationToken(),
        null);
  }

  private static WorkOrder order(WorkOrderStatus status) {
    return new WorkOrder(
        "wo-1",
        "run-parent",
        "web:u:agent",
        "run-child",
        "web:u:agent:wo-wo-1",
        "key-1",
        "fp",
        "agent",
        "agent",
        DelegationMode.SYNC,
        1,
        "u1",
        "trace-1",
        "检索甲",
        "{\"prompt\":\"检索\",\"data\":{}}",
        List.of("grep", "read_file"),
        null,
        60_000L,
        status,
        null,
        null,
        0L,
        null,
        null,
        null,
        NOW,
        NOW,
        null,
        NOW);
  }
}
