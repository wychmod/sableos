package com.sableos.core.delegation;

import java.util.Map;
import java.util.Set;

/**
 * 派工请求。
 *
 * @param idempotencyKey 父运行内幂等键；为空时由服务端按请求指纹派生
 * @param targetProfileName 目标 Agent；为空表示当前 Agent
 * @param mode 委派模式；为空按 {@link DelegationMode#SYNC}
 * @param taskTitle 工单标题
 * @param taskPrompt 交给子运行的明确任务指令
 * @param taskData 结构化任务数据（跨 Agent 时按白名单字段过滤）
 * @param requestedTools 本次工单请求授权的工具；为空时取父方可委派池
 * @param asyncBudgetMs 异步工单独立预算（毫秒）
 */
public record WorkOrderRequest(
    String idempotencyKey,
    String targetProfileName,
    DelegationMode mode,
    String taskTitle,
    String taskPrompt,
    Map<String, Object> taskData,
    Set<String> requestedTools,
    Long asyncBudgetMs) {

  public WorkOrderRequest {
    mode = (mode == null) ? DelegationMode.SYNC : mode;
    taskData = (taskData == null) ? Map.of() : Map.copyOf(taskData);
    requestedTools = (requestedTools == null) ? Set.of() : Set.copyOf(requestedTools);
  }
}
