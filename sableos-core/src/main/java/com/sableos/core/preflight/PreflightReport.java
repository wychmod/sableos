package com.sableos.core.preflight;

import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunStatus;
import java.time.Instant;
import java.util.List;

/**
 * 试跑报告（字段对齐 {@code contracts/preflight-api.md} §2）。
 *
 * @param runId 运行标识
 * @param sessionId 隔离的临时会话标识
 * @param traceId 运行检索用链路标识
 * @param profileName Agent 名
 * @param mode 运行模式
 * @param config 配置版本视图
 * @param status 018 运行状态
 * @param terminalReason 018 终态原因
 * @param partialOutputIncomplete 是否有未完成的输出
 * @param previewText 报告正文（已脱敏与截断）
 * @param previewTruncated 正文是否被截断
 * @param sources 数据来源
 * @param plannedChannels 计划通知渠道
 * @param testDelivery 测试投递结论
 * @param toolSteps 工具步骤
 * @param hookSteps Hook 步骤
 * @param stepsTruncated 步骤是否被截断
 * @param updatedAt 本次观测时间
 */
public record PreflightReport(
    String runId,
    String sessionId,
    String traceId,
    String profileName,
    RunMode mode,
    PreflightConfigView config,
    RunStatus status,
    String terminalReason,
    boolean partialOutputIncomplete,
    String previewText,
    boolean previewTruncated,
    List<SourceView> sources,
    List<PlannedChannelView> plannedChannels,
    TestDeliveryResult testDelivery,
    List<ToolStepView> toolSteps,
    List<HookStepView> hookSteps,
    boolean stepsTruncated,
    Instant updatedAt) {

  public PreflightReport {
    mode = (mode == null) ? RunMode.PREFLIGHT : mode;
    sources = (sources == null) ? List.of() : List.copyOf(sources);
    plannedChannels = (plannedChannels == null) ? List.of() : List.copyOf(plannedChannels);
    toolSteps = (toolSteps == null) ? List.of() : List.copyOf(toolSteps);
    hookSteps = (hookSteps == null) ? List.of() : List.copyOf(hookSteps);
    testDelivery = (testDelivery == null) ? TestDeliveryResult.notRequested() : testDelivery;
  }
}
