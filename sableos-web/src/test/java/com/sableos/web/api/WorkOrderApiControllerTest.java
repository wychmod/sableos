package com.sableos.web.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sableos.core.delegation.DelegationConflictException;
import com.sableos.core.delegation.DelegationContinuationIndex;
import com.sableos.core.delegation.DelegationMode;
import com.sableos.core.delegation.DelegationRejectionReason;
import com.sableos.core.delegation.DelegationService;
import com.sableos.core.delegation.WorkOrder;
import com.sableos.core.delegation.WorkOrderAuditView;
import com.sableos.core.delegation.WorkOrderNotFoundException;
import com.sableos.core.delegation.WorkOrderStatus;
import com.sableos.core.provider.Usage;
import com.sableos.core.run.RunAuditReader;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.web.GlobalExceptionHandler;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 023：工单四端点的 HTTP 契约（固定 5 字段信封、404 / 409 / 429 映射、取消幂等）。 */
class WorkOrderApiControllerTest {

  private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

  private DelegationService delegationService;
  private DelegationContinuationIndex continuationIndex;
  private MockMvc mvc;

  @BeforeEach
  void setUp() {
    delegationService = mock(DelegationService.class);
    continuationIndex = mock(DelegationContinuationIndex.class);
    mvc =
        MockMvcBuilders.standaloneSetup(
                new WorkOrderApiController(delegationService, continuationIndex))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
  }

  @Test
  @DisplayName("按父运行列出子工单：200 + 固定 5 字段信封 + 不含子会话历史")
  void listByParentRun() throws Exception {
    when(delegationService.listByParentRun(any(), anyString()))
        .thenReturn(List.of(order(WorkOrderStatus.COMPLETED)));

    mvc.perform(get("/api/v1/runs/run-parent/work-orders"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").exists())
        .andExpect(jsonPath("$.message").exists())
        .andExpect(jsonPath("$.timestamp").exists())
        .andExpect(jsonPath("$.traceId").value(org.hamcrest.Matchers.nullValue()))
        .andExpect(jsonPath("$.data.parentRunId").value("run-parent"))
        .andExpect(jsonPath("$.data.count").value(1))
        .andExpect(jsonPath("$.data.items[0].workOrderId").value("wo-1"))
        .andExpect(jsonPath("$.data.items[0].grantedTools[0]").value("grep"))
        .andExpect(jsonPath("$.data.items[0].messages").doesNotExist());
  }

  @Test
  @DisplayName("查询单张工单：200")
  void getWorkOrder() throws Exception {
    when(delegationService.getWorkOrder(any(), anyString()))
        .thenReturn(order(WorkOrderStatus.RUNNING));

    mvc.perform(get("/api/v1/work-orders/wo-1"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.status").value("RUNNING"))
        .andExpect(jsonPath("$.data.childRunId").value("run-child"));
  }

  @Test
  @DisplayName("工单不存在：404")
  void unknownWorkOrderReturns404() throws Exception {
    when(delegationService.getWorkOrder(any(), anyString()))
        .thenThrow(new WorkOrderNotFoundException("wo-x"));

    mvc.perform(get("/api/v1/work-orders/wo-x"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value(404));
  }

  @Test
  @DisplayName("审计下钻：按子 runId 精确对账")
  void auditReturnsChildRunScopedRecords() throws Exception {
    RunRecord childRun =
        new RunRecord(
            "run-child",
            "web:u:agent:wo-wo-1",
            "run-parent",
            "agent",
            "delegation",
            RunMode.NORMAL,
            "u1",
            "trace-1",
            RunStatus.COMPLETED,
            "COMPLETED",
            null,
            false,
            1L,
            NOW,
            NOW,
            NOW.plusSeconds(60),
            NOW,
            NOW,
            null,
            null);
    RunAuditReader.RunAuditSnapshot snapshot =
        new RunAuditReader.RunAuditSnapshot(
            "run-child",
            List.of(
                new RunAuditReader.LlmCallAuditRecord(
                    1L,
                    "web:u:agent:wo-wo-1",
                    "run-child",
                    true,
                    1,
                    "mock",
                    "mock-model",
                    new Usage(10, 5, 15, null, null),
                    "trace-1",
                    true,
                    null,
                    12L,
                    NOW)),
            List.of());
    when(delegationService.readAudit(any(), anyString()))
        .thenReturn(new WorkOrderAuditView(order(WorkOrderStatus.COMPLETED), childRun, snapshot));

    mvc.perform(get("/api/v1/work-orders/wo-1/audit"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.childRunId").value("run-child"))
        .andExpect(jsonPath("$.data.childRunStatus").value("COMPLETED"))
        .andExpect(jsonPath("$.data.llmCalls[0].runId").value("run-child"))
        .andExpect(jsonPath("$.data.llmCalls[0].totalTokens").value(15));
  }

  @Test
  @DisplayName("取消工单：首次接受，重复取消保持 alreadyTerminal")
  void cancelIsIdempotent() throws Exception {
    when(delegationService.getWorkOrder(any(), anyString()))
        .thenReturn(order(WorkOrderStatus.RUNNING));
    when(delegationService.cancelWorkOrder(any(), anyString()))
        .thenReturn(order(WorkOrderStatus.CANCELLED));

    mvc.perform(post("/api/v1/work-orders/wo-1/cancel"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.status").value("CANCELLED"))
        .andExpect(jsonPath("$.data.cancelAccepted").value(true))
        .andExpect(jsonPath("$.data.alreadyTerminal").value(false));

    when(delegationService.getWorkOrder(any(), anyString()))
        .thenReturn(order(WorkOrderStatus.CANCELLED));
    when(delegationService.cancelWorkOrder(any(), anyString()))
        .thenReturn(order(WorkOrderStatus.CANCELLED));

    mvc.perform(post("/api/v1/work-orders/wo-1/cancel"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.cancelAccepted").value(false))
        .andExpect(jsonPath("$.data.alreadyTerminal").value(true));
  }

  @Test
  @DisplayName("委派冲突：幂等键参数冲突 → 409")
  void idempotencyConflictReturns409() throws Exception {
    when(delegationService.getWorkOrder(any(), anyString()))
        .thenThrow(
            new DelegationConflictException(
                DelegationRejectionReason.IDEMPOTENCY_KEY_CONFLICT, "同一幂等键已绑定不同请求参数"));
    mvc.perform(get("/api/v1/work-orders/wo-1")).andExpect(status().isConflict());
  }

  @Test
  @DisplayName("委派冲突：工单数量配额超限 → 429")
  void quotaExceededReturns429() throws Exception {
    when(delegationService.getWorkOrder(any(), anyString()))
        .thenThrow(
            new DelegationConflictException(
                DelegationRejectionReason.QUOTA_EXCEEDED, "单父运行工单数量已达上限：8"));
    mvc.perform(get("/api/v1/work-orders/wo-1")).andExpect(status().isTooManyRequests());
  }

  @Test
  @DisplayName("委派冲突：并发槽位不足 → 429")
  void concurrencyLimitReturns429() throws Exception {
    when(delegationService.getWorkOrder(any(), anyString()))
        .thenThrow(
            new DelegationConflictException(
                DelegationRejectionReason.CONCURRENCY_LIMIT_EXCEEDED, "单父运行并发子工单槽位已满"));
    mvc.perform(get("/api/v1/work-orders/wo-1")).andExpect(status().isTooManyRequests());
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
        status == WorkOrderStatus.COMPLETED ? "子任务完成" : null,
        null,
        1_000L,
        10,
        5,
        15,
        NOW,
        NOW,
        status.isTerminal() ? NOW : null,
        NOW);
  }

  @Test
  @DisplayName("054 续派候选：200 + 固定 5 字段信封 + 只含引用 / 状态 / 摘要")
  void listContinuations() throws Exception {
    when(continuationIndex.listContinuationCandidates(any(), anyString()))
        .thenReturn(
            List.of(
                new DelegationContinuationIndex.ContinuationView(
                    "wo-1", "web:u:agent:wo-wo-1", "COMPLETED", NOW, "## 结论\n可以启动。", 2)));

    mvc.perform(get("/api/v1/sessions/web:u:agent/delegations/continuations"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").exists())
        .andExpect(jsonPath("$.message").exists())
        .andExpect(jsonPath("$.timestamp").exists())
        .andExpect(jsonPath("$.traceId").value(org.hamcrest.Matchers.nullValue()))
        .andExpect(jsonPath("$.data.parentSessionId").value("web:u:agent"))
        .andExpect(jsonPath("$.data.count").value(1))
        .andExpect(jsonPath("$.data.items[0].workOrderId").value("wo-1"))
        .andExpect(jsonPath("$.data.items[0].childSessionId").value("web:u:agent:wo-wo-1"))
        .andExpect(jsonPath("$.data.items[0].status").value("COMPLETED"))
        .andExpect(jsonPath("$.data.items[0].continuationCount").value(2))
        .andExpect(jsonPath("$.data.items[0].messages").doesNotExist());
  }

  @Test
  @DisplayName("054 续派候选：父会话越权由服务层 403 透传")
  void listContinuationsForbidden() throws Exception {
    when(continuationIndex.listContinuationCandidates(any(), anyString()))
        .thenThrow(new com.sableos.core.security.ForbiddenException("Access denied"));

    mvc.perform(get("/api/v1/sessions/web:u:other/delegations/continuations"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value(403));
  }
}
