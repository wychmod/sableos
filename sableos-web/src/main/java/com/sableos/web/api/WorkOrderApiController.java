package com.sableos.web.api;

import com.sableos.core.delegation.DelegationContinuationIndex;
import com.sableos.core.delegation.DelegationService;
import com.sableos.core.delegation.WorkOrder;
import com.sableos.core.delegation.WorkOrderAuditView;
import com.sableos.core.run.RunAuditReader;
import com.sableos.core.run.RunRecord;
import com.sableos.core.security.PrincipalContext;
import com.sableos.web.api.dto.ContinuationListView;
import com.sableos.web.api.dto.ContinuationViewDto;
import com.sableos.web.api.dto.LlmCallAuditView;
import com.sableos.web.api.dto.ToolInvocationAuditView;
import com.sableos.web.api.dto.WorkOrderAuditResponseView;
import com.sableos.web.api.dto.WorkOrderCancelView;
import com.sableos.web.api.dto.WorkOrderListView;
import com.sableos.web.api.dto.WorkOrderView;
import com.sableos.web.common.ApiResponse;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Instant;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 023：受控子 Agent 委派工单的查询、审计下钻与取消端点。
 *
 * <p>鉴权复用 018：服务层按 018 {@code AccessAuthorizer} 判定（未认证 401、越权 403、工单不存在 404）；本控制器只做形状映射， 全部响应为固定 5
 * 字段 {@link ApiResponse}。
 */
@RestController
@SuppressFBWarnings(
    value = "SPRING_ENDPOINT",
    justification = "四个端点均在服务层调用 AccessAuthorizer：未认证 401、越权 403、工单不存在 404。")
public class WorkOrderApiController {

  private final DelegationService delegationService;

  /** 054：续派候选只读查询；未装配时该端点返回空列表（不伪造可续派）。 */
  private final DelegationContinuationIndex continuationIndex;

  /** 023 既有单参形态（测试与未装配续派索引的切片）。 */
  public WorkOrderApiController(DelegationService delegationService) {
    this(delegationService, null);
  }

  /** 054：生产装配（续派索引与委派服务共享同一实例，均为可选能力的只读查询）。 */
  @org.springframework.beans.factory.annotation.Autowired
  public WorkOrderApiController(
      DelegationService delegationService, DelegationContinuationIndex continuationIndex) {
    this.delegationService = delegationService;
    this.continuationIndex = continuationIndex;
  }

  /**
   * 054：按父会话列出可续派的子会话（已完成的只读工单）。
   *
   * <p>鉴权语义沿用 023：服务层 {@code AccessAuthorizer} 判定未认证 401、越权 403；父会话不存在按空列表返回（不泄露存在性）。
   */
  @GetMapping("/api/v1/sessions/{sessionId}/delegations/continuations")
  public ApiResponse<ContinuationListView> listContinuations(@PathVariable String sessionId) {
    if (continuationIndex == null) {
      return ApiResponse.ok(new ContinuationListView(sessionId, 0, List.of()));
    }
    List<ContinuationViewDto> items =
        continuationIndex.listContinuationCandidates(PrincipalContext.current(), sessionId).stream()
            .map(ContinuationViewDto::from)
            .toList();
    return ApiResponse.ok(new ContinuationListView(sessionId, items.size(), items));
  }

  /** 按父运行列出全部子工单。 */
  @GetMapping("/api/v1/runs/{runId}/work-orders")
  public ApiResponse<WorkOrderListView> listByParentRun(@PathVariable String runId) {
    List<WorkOrderView> items =
        delegationService.listByParentRun(PrincipalContext.current(), runId).stream()
            .map(WorkOrderView::from)
            .toList();
    return ApiResponse.ok(new WorkOrderListView(runId, items.size(), items));
  }

  /** 查询单张工单。 */
  @GetMapping("/api/v1/work-orders/{workOrderId}")
  public ApiResponse<WorkOrderView> get(@PathVariable String workOrderId) {
    WorkOrder order = delegationService.getWorkOrder(PrincipalContext.current(), workOrderId);
    return ApiResponse.ok(WorkOrderView.from(order));
  }

  /** 下钻读取该工单对应子运行的真实记录与模型 / 工具审计。 */
  @GetMapping("/api/v1/work-orders/{workOrderId}/audit")
  public ApiResponse<WorkOrderAuditResponseView> audit(@PathVariable String workOrderId) {
    WorkOrderAuditView view = delegationService.readAudit(PrincipalContext.current(), workOrderId);
    WorkOrder order = view.workOrder();
    RunRecord childRun = view.childRun();
    RunAuditReader.RunAuditSnapshot snapshot = view.auditSnapshot();
    return ApiResponse.ok(
        new WorkOrderAuditResponseView(
            order.workOrderId(),
            order.parentRunId(),
            order.childRunId(),
            order.childSessionId(),
            childRun == null ? null : childRun.status().name(),
            childRun == null ? null : childRun.terminalReason(),
            childRun == null ? null : text(childRun.startedAt()),
            childRun == null ? null : text(childRun.finishedAt()),
            snapshot.llmCalls().stream().map(WorkOrderApiController::toLlm).toList(),
            snapshot.toolInvocations().stream().map(WorkOrderApiController::toTool).toList()));
  }

  /** 幂等取消单张工单及其控制的子运行。 */
  @PostMapping("/api/v1/work-orders/{workOrderId}/cancel")
  public ApiResponse<WorkOrderCancelView> cancel(@PathVariable String workOrderId) {
    WorkOrder before = delegationService.getWorkOrder(PrincipalContext.current(), workOrderId);
    boolean alreadyTerminal = before.status().isTerminal();
    WorkOrder after = delegationService.cancelWorkOrder(PrincipalContext.current(), workOrderId);
    boolean accepted = !alreadyTerminal && after.status().isTerminal();
    return ApiResponse.ok(
        new WorkOrderCancelView(
            after.workOrderId(),
            after.status().name(),
            accepted,
            alreadyTerminal,
            text(after.finishedAt())));
  }

  private static LlmCallAuditView toLlm(RunAuditReader.LlmCallAuditRecord record) {
    return new LlmCallAuditView(
        record.id(),
        record.runId(),
        record.runAssociationAvailable(),
        record.attemptIndex(),
        record.provider(),
        record.model(),
        record.usage() == null ? null : record.usage().promptTokens(),
        record.usage() == null ? null : record.usage().completionTokens(),
        record.usage() == null ? null : record.usage().totalTokens(),
        record.success(),
        record.errorMessage(),
        record.durationMs(),
        text(record.createdAt()));
  }

  private static ToolInvocationAuditView toTool(RunAuditReader.ToolInvocationAuditRecord record) {
    return new ToolInvocationAuditView(
        record.id(),
        record.runId(),
        record.runAssociationAvailable(),
        record.toolCallId(),
        record.executionMode(),
        record.toolName(),
        record.success(),
        record.errorMessage(),
        record.durationMs(),
        text(record.createdAt()),
        record.inputMinimized(),
        record.inputSummary());
  }

  private static String text(Instant instant) {
    return instant == null ? null : instant.toString();
  }
}
