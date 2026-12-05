package com.sableos.tool.builtin;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalContext;
import com.sableos.core.security.UnauthenticatedException;
import com.sableos.core.task.TaskMutationResult;
import com.sableos.core.task.TaskScopeType;
import com.sableos.core.task.TeamTask;
import com.sableos.core.task.TeamTaskService;
import com.sableos.core.task.TeamTaskStatus;
import com.sableos.core.tool.SideEffectClass;
import com.sableos.core.tool.ToolAttributes;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * 内置共享团队任务工具（024）：{@code team_task_list} / {@code team_task_create} / {@code team_task_claim} /
 * {@code team_task_update}。
 *
 * <p>与 {@code todo_write} <b>严格隔离</b>：本类只按单项 {@code taskId} 读写 {@code team_tasks}，绝不做整表覆盖， 也绝不触碰
 * {@code session_todos}；反之 {@code todo_write} 的全量替换对共享任务零副作用。
 *
 * <p>安全边界：主体唯一取自 018 {@link PrincipalContext}（服务端已验证），缺主体直接拒绝、绝不回退匿名； 范围级对象权限由 {@link
 * TeamTaskService} 内的 {@code TaskScopeAuthorizer} 逐次校验（401 / 403）。本工具自身不碰文件、进程或网络， 没有涉外目标可供沙箱校验（见
 * {@code ToolSandboxWiringTest.EXEMPTIONS}）；执行审计仍由 {@code ToolExecutor} 落 {@code tool_invocations}。
 */
public class TeamTaskTools {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final TeamTaskService teamTaskService;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：协作者为注入的编排服务，本类不返回它、也不暴露其内部状态。" + "撤销条件：新增暴露该字段的 getter。")
  public TeamTaskTools(TeamTaskService teamTaskService) {
    this.teamTaskService = teamTaskService;
  }

  /** 列出协作范围下的共享任务、负责人、版本号、状态与前置依赖。 */
  @Tool(name = "team_task_list", description = "列出指定协作范围下的共享任务（含负责人、状态、版本号与前置依赖）；只读，不会改动任何任务")
  @ToolAttributes(
      readOnly = true,
      parallelizable = true,
      sideEffectClass = SideEffectClass.READ_ONLY)
  public String teamTaskList(
      @ToolParam(required = true, description = "协作范围标识（工单 ID 或团队标识）") String scopeId) {
    Principal principal = requirePrincipal();
    List<TeamTask> tasks = teamTaskService.listScopeTasks(principal, scopeId);
    return toJson(
        Map.of(
            "scopeId",
            scopeId,
            "total",
            tasks.size(),
            "tasks",
            tasks.stream().map(TeamTaskTools::view).toList()));
  }

  /** 在范围内创建一项带稳定 ID 与前置依赖的共享任务。 */
  @Tool(
      name = "team_task_create",
      description =
          "在协作范围内创建一项共享任务（稳定 taskId + 前置依赖）；需该范围的负责人权限，" + "重复提交同一 idempotency_key 不会产生第二个任务")
  @ToolAttributes(readOnly = false, parallelizable = false, sideEffectClass = SideEffectClass.WRITE)
  public String teamTaskCreate(
      @ToolParam(required = true, description = "协作范围标识") String scopeId,
      @ToolParam(required = true, description = "范围类型：WORK_ORDER 或 TEAM") String scopeType,
      @ToolParam(required = true, description = "任务标题（≤256 字符）") String title,
      @ToolParam(required = false, description = "任务说明") String description,
      @ToolParam(required = false, description = "初始负责人主体 ID") String assigneePrincipalId,
      @ToolParam(required = false, description = "前置依赖任务 ID 列表") List<String> dependsOnTaskIds,
      @ToolParam(required = false, description = "关联工单 ID") String workOrderId,
      @ToolParam(required = false, description = "幂等键；留空则不做幂等保护") String idempotencyKey) {
    Principal principal = requirePrincipal();
    TaskMutationResult result =
        teamTaskService.createTask(
            principal,
            new TeamTaskService.CreateTeamTaskCommand(
                scopeId,
                parseScopeType(scopeType),
                workOrderId,
                null,
                null,
                title,
                description,
                assigneePrincipalId,
                dependsOnTaskIds,
                idempotencyKey));
    return toJson(mutationView(result));
  }

  /** 领取指定共享任务。 */
  @Tool(
      name = "team_task_claim",
      description = "领取指定共享任务（需期望版本号）；startImmediately=true 时要求全部前置依赖已完成，" + "否则返回冲突并点名未完成前置")
  @ToolAttributes(readOnly = false, parallelizable = false, sideEffectClass = SideEffectClass.WRITE)
  public String teamTaskClaim(
      @ToolParam(required = true, description = "任务标识 taskId") String taskId,
      @ToolParam(required = true, description = "期望版本号（正整数）") long expectedVersion,
      @ToolParam(required = false, description = "是否立即进入执行；默认 false 只认领不开始")
          Boolean startImmediately,
      @ToolParam(required = false, description = "幂等键；留空则不做幂等保护") String idempotencyKey) {
    Principal principal = requirePrincipal();
    TaskMutationResult result =
        teamTaskService.claimTask(
            principal,
            new TeamTaskService.ClaimTeamTaskCommand(
                taskId, expectedVersion, Boolean.TRUE.equals(startImmediately), idempotencyKey));
    return toJson(mutationView(result));
  }

  /** 单项更新共享任务的状态、阻塞原因、负责人或依赖。 */
  @Tool(
      name = "team_task_update",
      description = "单项更新共享任务的状态、阻塞原因、负责人或前置依赖（需期望版本号）；" + "只改这一项，绝不做整表覆盖，也不会影响会话任务清单")
  @ToolAttributes(readOnly = false, parallelizable = false, sideEffectClass = SideEffectClass.WRITE)
  public String teamTaskUpdate(
      @ToolParam(required = true, description = "任务标识 taskId") String taskId,
      @ToolParam(required = true, description = "期望版本号（正整数）") long expectedVersion,
      @ToolParam(
              required = false,
              description = "目标状态：PENDING/CLAIMED/IN_PROGRESS/BLOCKED/COMPLETED/CANCELLED")
          String status,
      @ToolParam(required = false, description = "阻塞原因（进入 BLOCKED 时必填）") String blockedReason,
      @ToolParam(required = false, description = "新负责人主体 ID（需负责人权限）") String assigneePrincipalId,
      @ToolParam(required = false, description = "新的前置依赖任务 ID 列表（需负责人权限）")
          List<String> dependsOnTaskIds,
      @ToolParam(required = false, description = "幂等键；留空则不做幂等保护") String idempotencyKey) {
    Principal principal = requirePrincipal();
    TaskMutationResult result =
        teamTaskService.updateTask(
            principal,
            new TeamTaskService.UpdateTeamTaskCommand(
                taskId,
                expectedVersion,
                null,
                null,
                parseStatus(status),
                assigneePrincipalId,
                false,
                blockedReason,
                false,
                null,
                dependsOnTaskIds,
                idempotencyKey));
    return toJson(mutationView(result));
  }

  private static Principal requirePrincipal() {
    Principal principal = PrincipalContext.currentOrNull();
    if (principal == null || !principal.isAuthenticated()) {
      throw new UnauthenticatedException("共享任务工具需要已认证主体");
    }
    return principal;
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

  private static Map<String, Object> mutationView(TaskMutationResult result) {
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("task", view(result.task()));
    view.put("idempotentReplay", result.idempotentReplay());
    return view;
  }

  private static Map<String, Object> view(TeamTask task) {
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("taskId", task.taskId());
    view.put("scopeId", task.scopeId());
    view.put("scopeType", task.scopeType().name());
    view.put("workOrderId", task.workOrderId());
    view.put("childRunId", task.childRunId());
    view.put("title", task.title());
    view.put("status", task.status().name());
    view.put("assigneePrincipalId", task.assigneePrincipalId());
    view.put("blockedReason", task.blockedReason());
    view.put("version", task.version());
    view.put("dependsOnTaskIds", task.dependsOnTaskIds());
    view.put("updatedAt", task.updatedAt() == null ? null : task.updatedAt().toString());
    view.put("completedAt", task.completedAt() == null ? null : task.completedAt().toString());
    return view;
  }

  private static String toJson(Map<String, Object> view) {
    try {
      return MAPPER.writeValueAsString(view);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("共享任务工具结果无法序列化", e);
    }
  }
}
