package com.sableos.web.api.dto;

/**
 * 共享任务变更结果视图（024）。
 *
 * @param task 变更后的任务快照
 * @param idempotentReplay 是否为幂等重放（true 表示未产生新的状态变化与审计行）
 */
public record TeamTaskMutationView(TeamTaskView task, boolean idempotentReplay) {}
