package com.sableos.web.api;

import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalContext;
import com.sableos.core.task.TaskMutationResult;
import com.sableos.core.task.TaskScopeType;
import com.sableos.core.task.TeamTask;
import com.sableos.core.task.TeamTaskAuditEntry;
import com.sableos.core.task.TeamTaskReconcileView;
import com.sableos.core.task.TeamTaskService;
import com.sableos.core.task.TeamTaskStatus;
import com.sableos.web.api.dto.ClaimTeamTaskRequest;
import com.sableos.web.api.dto.CreateTeamTaskRequest;
import com.sableos.web.api.dto.TeamTaskListView;
import com.sableos.web.api.dto.TeamTaskMutationView;
import com.sableos.web.api.dto.TeamTaskReconcileViewDto;
import com.sableos.web.api.dto.TeamTaskView;
import com.sableos.web.api.dto.UpdateTeamTaskRequest;
import com.sableos.web.common.ApiResponse;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 共享团队任务门面（024）。所有鉴权与并发判定都在 {@link TeamTaskService} 内完成，本层只做 DTO 映射与协议头处理。
 *
 * <p>协议：成功响应恒带 {@code ETag: "<version>"}；变更请求的期望版本来自请求体 {@code expectedVersion} 或 {@code If-Match}
 * 头（二者同时出现必须一致）；幂等重放回 {@code X-Idempotent-Replay: true}。
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Team Tasks", description = "共享团队任务与工单对账（024）")
@SuppressFBWarnings(
    value = "SPRING_ENDPOINT",
    justification =
        "核心阶段 Web 层无认证是既定前提（技术方案 §7.5）；本组端点自身先过 018 "
            + "AccessAuthorizer 与 TaskScopeAuthorizer（401 / 403），暴露面另由部署方式兜底。")
public class TeamTaskApiController {

  private static final String IDEMPOTENCY_HEADER = "Idempotency-Key";
  private static final String REPLAY_HEADER = "X-Idempotent-Replay";
  private static final String WEAK_ETAG_PREFIX = "W/";
  private static final String ETAG_QUOTE = "\"";
  private static final int QUOTED_ETAG_MIN_LENGTH = 2;

  private final TeamTaskService teamTaskService;

  public TeamTaskApiController(TeamTaskService teamTaskService) {
    this.teamTaskService = teamTaskService;
  }

  /** 在范围内创建共享任务。 */
  @PostMapping("/scopes/{scopeId}/tasks")
  @Operation(summary = "创建共享任务")
  public ResponseEntity<ApiResponse<TeamTaskMutationView>> createTask(
      @PathVariable String scopeId,
      @RequestBody(required = false) CreateTeamTaskRequest request,
      @RequestHeader(name = IDEMPOTENCY_HEADER, required = false) String idempotencyHeader) {
    CreateTeamTaskRequest body = request == null ? emptyCreate() : request;
    TaskMutationResult result =
        teamTaskService.createTask(
            principal(),
            new TeamTaskService.CreateTeamTaskCommand(
                scopeId,
                parseScopeType(body.scopeType()),
                body.workOrderId(),
                body.childRunId(),
                body.sessionId(),
                body.title(),
                body.description(),
                body.assigneePrincipalId(),
                body.dependsOnTaskIds(),
                resolveIdempotencyKey(body.idempotencyKey(), idempotencyHeader)));
    return mutationResponse(result);
  }

  /** 列出范围内的全部共享任务。 */
  @GetMapping("/scopes/{scopeId}/tasks")
  @Operation(summary = "列出范围内的共享任务")
  public ResponseEntity<ApiResponse<TeamTaskListView>> listScopeTasks(
      @PathVariable String scopeId) {
    List<TeamTask> tasks = teamTaskService.listScopeTasks(principal(), scopeId);
    List<TeamTaskView> items = new ArrayList<>(tasks.size());
    for (TeamTask task : tasks) {
      items.add(toView(task));
    }
    return ResponseEntity.ok(
        ApiResponse.ok(new TeamTaskListView(scopeId, items.size(), List.copyOf(items))));
  }

  /** 读取单个共享任务详情。 */
  @GetMapping("/tasks/{taskId}")
  @Operation(summary = "读取单个共享任务详情")
  public ResponseEntity<ApiResponse<TeamTaskView>> getTask(@PathVariable String taskId) {
    TeamTask task = teamTaskService.getTask(principal(), taskId);
    return ResponseEntity.ok()
        .header(HttpHeaders.ETAG, etag(task.version()))
        .body(ApiResponse.ok(toView(task)));
  }

  /** 单项更新共享任务。 */
  @PatchMapping("/tasks/{taskId}")
  @Operation(summary = "单项更新共享任务")
  public ResponseEntity<ApiResponse<TeamTaskMutationView>> updateTask(
      @PathVariable String taskId,
      @RequestBody(required = false) UpdateTeamTaskRequest request,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @RequestHeader(name = IDEMPOTENCY_HEADER, required = false) String idempotencyHeader) {
    UpdateTeamTaskRequest body = request == null ? emptyUpdate() : request;
    long expectedVersion = resolveExpectedVersion(body.expectedVersion(), ifMatch);
    TaskMutationResult result =
        teamTaskService.updateTask(
            principal(),
            new TeamTaskService.UpdateTeamTaskCommand(
                taskId,
                expectedVersion,
                body.title(),
                body.description(),
                parseStatus(body.status()),
                body.assigneePrincipalId(),
                Boolean.TRUE.equals(body.clearAssignee()),
                body.blockedReason(),
                Boolean.TRUE.equals(body.clearBlockedReason()),
                body.childRunId(),
                body.dependsOnTaskIds(),
                resolveIdempotencyKey(body.idempotencyKey(), idempotencyHeader)));
    return mutationResponse(result);
  }

  /** 领取共享任务。 */
  @PostMapping("/tasks/{taskId}/claim")
  @Operation(summary = "领取共享任务")
  public ResponseEntity<ApiResponse<TeamTaskMutationView>> claimTask(
      @PathVariable String taskId,
      @RequestBody(required = false) ClaimTeamTaskRequest request,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @RequestHeader(name = IDEMPOTENCY_HEADER, required = false) String idempotencyHeader) {
    ClaimTeamTaskRequest body = request == null ? emptyClaim() : request;
    long expectedVersion = resolveExpectedVersion(body.expectedVersion(), ifMatch);
    TaskMutationResult result =
        teamTaskService.claimTask(
            principal(),
            new TeamTaskService.ClaimTeamTaskCommand(
                taskId,
                expectedVersion,
                Boolean.TRUE.equals(body.startImmediately()),
                resolveIdempotencyKey(body.idempotencyKey(), idempotencyHeader)));
    return mutationResponse(result);
  }

  /** 读取范围工单对账视图。 */
  @GetMapping("/scopes/{scopeId}/tasks/reconcile")
  @Operation(summary = "读取范围工单对账视图")
  public ResponseEntity<ApiResponse<TeamTaskReconcileViewDto>> reconcileScope(
      @PathVariable String scopeId) {
    TeamTaskReconcileView view = teamTaskService.reconcileScope(principal(), scopeId);
    return ResponseEntity.ok(ApiResponse.ok(toReconcileDto(view)));
  }

  // ---------- 协议 ----------

  private static Principal principal() {
    return PrincipalContext.currentOrNull();
  }

  private static ResponseEntity<ApiResponse<TeamTaskMutationView>> mutationResponse(
      TaskMutationResult result) {
    return ResponseEntity.ok()
        .header(HttpHeaders.ETAG, etag(result.task().version()))
        .header(REPLAY_HEADER, Boolean.toString(result.idempotentReplay()))
        .body(
            ApiResponse.ok(
                new TeamTaskMutationView(toView(result.task()), result.idempotentReplay())));
  }

  /** {@code ETag} 只放纯版本号，不带弱校验标记，调用方可直接回填 {@code If-Match}。 */
  static String etag(long version) {
    return ETAG_QUOTE + version + ETAG_QUOTE;
  }

  private static long resolveExpectedVersion(Long fromBody, String ifMatch) {
    Long fromHeader = parseIfMatch(ifMatch);
    if (fromBody != null && fromHeader != null && !fromBody.equals(fromHeader)) {
      throw new IllegalArgumentException("If-Match 与请求体 expectedVersion 不一致");
    }
    long resolved;
    if (fromBody != null) {
      resolved = fromBody;
    } else if (fromHeader != null) {
      resolved = fromHeader;
    } else {
      throw new IllegalArgumentException("必须提供 expectedVersion 或 If-Match");
    }
    return resolved;
  }

  private static Long parseIfMatch(String ifMatch) {
    if (ifMatch == null || ifMatch.isBlank()) {
      return null;
    }
    String value = ifMatch.trim();
    if (value.startsWith(WEAK_ETAG_PREFIX)) {
      value = value.substring(WEAK_ETAG_PREFIX.length()).trim();
    }
    if (value.length() >= QUOTED_ETAG_MIN_LENGTH
        && value.startsWith(ETAG_QUOTE)
        && value.endsWith(ETAG_QUOTE)) {
      value = value.substring(ETAG_QUOTE.length(), value.length() - ETAG_QUOTE.length());
    }
    try {
      return Long.valueOf(value);
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("If-Match 必须是版本号");
    }
  }

  private static String resolveIdempotencyKey(String fromBody, String fromHeader) {
    boolean bodyPresent = fromBody != null && !fromBody.isBlank();
    boolean headerPresent = fromHeader != null && !fromHeader.isBlank();
    if (bodyPresent && headerPresent && !fromBody.trim().equals(fromHeader.trim())) {
      throw new IllegalArgumentException("Idempotency-Key 请求头与请求体不一致");
    }
    return bodyPresent ? fromBody : fromHeader;
  }

  private static CreateTeamTaskRequest emptyCreate() {
    return new CreateTeamTaskRequest(null, null, null, null, null, null, null, null, null);
  }

  private static UpdateTeamTaskRequest emptyUpdate() {
    return new UpdateTeamTaskRequest(
        null, null, null, null, null, null, null, null, null, null, null);
  }

  private static ClaimTeamTaskRequest emptyClaim() {
    return new ClaimTeamTaskRequest(null, null, null);
  }

  private static TaskScopeType parseScopeType(String value) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException("scopeType 不能为空（WORK_ORDER 或 TEAM）");
    }
    try {
      return TaskScopeType.valueOf(value.trim().toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("scopeType 非法：" + value + "（只允许 WORK_ORDER、TEAM）");
    }
  }

  private static TeamTaskStatus parseStatus(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    try {
      return TeamTaskStatus.valueOf(value.trim().toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("status 非法：" + value);
    }
  }

  // ---------- 映射 ----------

  static TeamTaskView toView(TeamTask task) {
    return new TeamTaskView(
        task.taskId(),
        task.scopeId(),
        task.scopeType().name(),
        task.workOrderId(),
        task.childRunId(),
        task.sessionId(),
        task.title(),
        task.description(),
        task.status().name(),
        task.assigneePrincipalId(),
        task.createdByPrincipalId(),
        task.blockedReason(),
        task.version(),
        task.dependsOnTaskIds(),
        text(task.createdAt()),
        text(task.updatedAt()),
        text(task.completedAt()));
  }

  static TeamTaskReconcileViewDto toReconcileDto(TeamTaskReconcileView view) {
    List<TeamTaskReconcileViewDto.ReconciledTaskView> tasks = new ArrayList<>(view.tasks().size());
    for (TeamTaskReconcileView.ReconciledTaskItem item : view.tasks()) {
      tasks.add(toReconciledTask(item));
    }
    List<TeamTaskReconcileViewDto.TeamTaskAuditView> audit =
        new ArrayList<>(view.recentAudit().size());
    for (TeamTaskAuditEntry entry : view.recentAudit()) {
      audit.add(toAuditView(entry));
    }
    return new TeamTaskReconcileViewDto(
        view.scopeId(),
        view.scopeType().name(),
        toWorkOrderView(view.workOrder()),
        List.copyOf(tasks),
        List.copyOf(audit),
        text(view.generatedAt()));
  }

  private static TeamTaskReconcileViewDto.ReconciledTaskView toReconciledTask(
      TeamTaskReconcileView.ReconciledTaskItem item) {
    List<TeamTaskReconcileViewDto.UnmetDependencyView> unmet =
        new ArrayList<>(item.unmetDependencies().size());
    for (TeamTaskReconcileView.UnmetDependency dependency : item.unmetDependencies()) {
      unmet.add(
          new TeamTaskReconcileViewDto.UnmetDependencyView(
              dependency.taskId(),
              dependency.title(),
              dependency.status() == null ? null : dependency.status().name(),
              dependency.blockedReason()));
    }
    List<TeamTaskReconcileViewDto.TeamTaskAuditView> audit =
        new ArrayList<>(item.auditEntries().size());
    for (TeamTaskAuditEntry entry : item.auditEntries()) {
      audit.add(toAuditView(entry));
    }
    return new TeamTaskReconcileViewDto.ReconciledTaskView(
        toView(item.task()),
        item.effectiveBlocked(),
        List.copyOf(unmet),
        item.blockingReasons(),
        toChildRunView(item.childRun()),
        List.copyOf(audit));
  }

  private static TeamTaskReconcileViewDto.TeamTaskAuditView toAuditView(TeamTaskAuditEntry entry) {
    return new TeamTaskReconcileViewDto.TeamTaskAuditView(
        entry.id(),
        entry.taskId(),
        entry.scopeId(),
        entry.action(),
        entry.actorPrincipalId(),
        entry.fromStatus() == null ? null : entry.fromStatus().name(),
        entry.toStatus().name(),
        entry.fromVersion(),
        entry.toVersion(),
        entry.traceId(),
        text(entry.createdAt()));
  }

  private static TeamTaskReconcileViewDto.WorkOrderSummaryView toWorkOrderView(
      TeamTaskReconcileView.WorkOrderSummary summary) {
    if (summary == null) {
      return null;
    }
    return new TeamTaskReconcileViewDto.WorkOrderSummaryView(
        summary.workOrderId(),
        summary.status(),
        summary.parentRunId(),
        summary.childSessionId(),
        summary.childRunId());
  }

  private static TeamTaskReconcileViewDto.ChildRunSummaryView toChildRunView(
      TeamTaskReconcileView.ChildRunSummary summary) {
    if (summary == null) {
      return null;
    }
    return new TeamTaskReconcileViewDto.ChildRunSummaryView(
        summary.runId(),
        summary.status(),
        summary.terminalReason(),
        summary.sessionId(),
        text(summary.finishedAt()));
  }

  private static String text(java.time.Instant instant) {
    return instant == null ? null : instant.toString();
  }
}
