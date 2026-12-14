package com.sableos.web.api.dto;

import java.util.List;

/**
 * 某次运行最新快照的只读视图（057 FR-015）。
 *
 * <p>只暴露「恢复前需要看到什么」：进度（待办 / 已确认结果 / 待处理调用）、待核对项、剩余预算、可恢复状态。绝不回传 {@code payload_json} 原文——那会绕过 048
 * 的最小化口径，把脱敏责任推给前端。
 *
 * @param runId 运行标识
 * @param sessionId 所属会话
 * @param checkpointId 快照标识
 * @param version 快照版本
 * @param kind 写入时机
 * @param status {@code RUNNING} / {@code COMPLETE}
 * @param terminalPhase 收尾阶段（非收尾为 null）
 * @param resumable 可恢复状态
 * @param createdAt 快照创建时刻
 * @param originalTaskPreview 原任务的前缀预览（已脱敏）
 * @param messageCount 快照时刻的会话消息条数
 * @param messagesTruncated 历史尾部副本是否被截断
 * @param todos 会话待办快照
 * @param pendingToolCalls 待处理调用
 * @param confirmedResults 已确认结果
 * @param toolActions 全部调用动作状态
 * @param remainingActiveBudgetMs 剩余活跃预算
 * @param pendingVerification 待核对项的人类可读描述
 * @param workspaceId 任务工作区标识（可空）
 * @param approvalBinding 审批绑定摘要（可空）
 */
public record RunCheckpointView(
    String runId,
    String sessionId,
    String checkpointId,
    long version,
    String kind,
    String status,
    String terminalPhase,
    String resumable,
    String createdAt,
    String originalTaskPreview,
    int messageCount,
    boolean messagesTruncated,
    List<TodoView> todos,
    List<PendingCallView> pendingToolCalls,
    List<ConfirmedResultView> confirmedResults,
    List<ToolActionView> toolActions,
    long remainingActiveBudgetMs,
    List<String> pendingVerification,
    String workspaceId,
    ApprovalBindingView approvalBinding) {

  public RunCheckpointView {
    todos = todos == null ? List.of() : List.copyOf(todos);
    pendingToolCalls = pendingToolCalls == null ? List.of() : List.copyOf(pendingToolCalls);
    confirmedResults = confirmedResults == null ? List.of() : List.copyOf(confirmedResults);
    toolActions = toolActions == null ? List.of() : List.copyOf(toolActions);
    pendingVerification =
        pendingVerification == null ? List.of() : List.copyOf(pendingVerification);
  }

  /**
   * 一条待办。
   *
   * @param content 任务描述
   * @param status {@code pending} / {@code in_progress} / {@code completed}
   * @param activeForm 进行中时的展示文案
   */
  public record TodoView(String content, String status, String activeForm) {}

  /**
   * 待处理调用。
   *
   * @param toolCallId 调用标识
   * @param toolName 工具名
   * @param argumentsSummary 已最小化的参数摘要
   */
  public record PendingCallView(String toolCallId, String toolName, String argumentsSummary) {}

  /**
   * 已确认结果。
   *
   * @param toolCallId 调用标识
   * @param toolName 工具名
   * @param success 工具是否成功
   * @param resultSummary 已脱敏结果摘要
   */
  public record ConfirmedResultView(
      String toolCallId, String toolName, boolean success, String resultSummary) {}

  /**
   * 工具调用动作状态。
   *
   * @param toolCallId 调用标识
   * @param toolName 工具名
   * @param sideEffect 副作用类别
   * @param outcome 结果确认度
   */
  public record ToolActionView(
      String toolCallId, String toolName, String sideEffect, String outcome) {}

  /**
   * 审批绑定摘要。
   *
   * @param interactionId 审批请求标识
   * @param logicalTarget 展示用目标
   * @param targetVersion 目标版本绑定串
   * @param paramsSummary 已脱敏参数摘要
   */
  public record ApprovalBindingView(
      String interactionId, String logicalTarget, String targetVersion, String paramsSummary) {}
}
