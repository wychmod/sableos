package com.sableos.core.preflight;

import java.time.Instant;

/**
 * V18 试跑扩展记录的 core 视图。运行状态、主体与会话仍以 018 记录为准。
 *
 * @param runId 与 018 运行一对一的标识
 * @param configVersion 不透明配置版本
 * @param configObservedAt 捕获配置输入的时刻
 * @param configSource 配置来源
 * @param policyRevision 生效试跑策略标识
 * @param preview 正文快照
 * @param details 安全明细
 * @param testDelivery 测试投递结论
 * @param updatedAt 扩展数据更新时间
 */
public record PreflightRun(
    String runId,
    String configVersion,
    Instant configObservedAt,
    PreflightConfigSource configSource,
    String policyRevision,
    PreflightPreview preview,
    PreflightDetails details,
    TestDeliveryResult testDelivery,
    Instant updatedAt) {

  public PreflightRun {
    configSource = (configSource == null) ? PreflightConfigSource.REGISTERED : configSource;
    preview = (preview == null) ? PreflightPreview.EMPTY : preview;
    details = (details == null) ? PreflightDetails.EMPTY : details;
    testDelivery = (testDelivery == null) ? TestDeliveryResult.notRequested() : testDelivery;
  }

  /** 受理时创建的空报告行。 */
  public static PreflightRun accepted(
      String runId, PreflightConfigSnapshot snapshot, String policyRevision, Instant now) {
    return new PreflightRun(
        runId,
        snapshot.configVersion(),
        snapshot.observedAt(),
        PreflightConfigSource.REGISTERED,
        policyRevision,
        PreflightPreview.EMPTY,
        PreflightDetails.EMPTY,
        TestDeliveryResult.notRequested(),
        now);
  }
}
