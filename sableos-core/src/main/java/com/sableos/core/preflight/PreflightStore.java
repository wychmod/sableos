package com.sableos.core.preflight;

import java.time.Instant;
import java.util.Optional;

/**
 * 试跑扩展数据存储契约（V18）。失败必须抛出，不静默丢审计。
 *
 * <p>带条件语义的方法都按 {@code data-model.md} 的状态机实现：{@code claimTestDelivery} 只能从 {@code NOT_REQUESTED}
 * 取得一次发送资格；{@code recordTestDeliveryWithoutSend} 只能从 {@code NOT_REQUESTED} 写入 {@code SIMULATED} /
 * {@code FAILED}；{@code settleTestDelivery} 只能从 {@code IN_PROGRESS} 补最终结果。
 */
public interface PreflightStore {

  /** 写入受理时的扩展行。 */
  void insert(PreflightRun run);

  /** 按运行标识读取扩展行。 */
  Optional<PreflightRun> findByRunId(String runId);

  /** 更新报告正文快照与观测时刻。 */
  void updatePreview(String runId, PreflightPreview preview, Instant observedAt);

  /**
   * 更新报告正文与安全明细。
   *
   * <p>默认只更新正文，让仅实现契约最小集的存储保持可用；JPA 实现应覆写为同时写入 {@code details_json}。
   */
  default void updateReport(
      String runId, PreflightPreview preview, PreflightDetails details, Instant observedAt) {
    updatePreview(runId, preview, observedAt);
  }

  /**
   * 原子取得唯一测试投递资格（{@code NOT_REQUESTED -> IN_PROGRESS}）。
   *
   * @return 首次取得返回 true；已经请求过（含已收敛）返回 false，调用方必须读取首次结论、不得重发
   */
  boolean claimTestDelivery(String runId, String toolCallId, String targetAlias, Instant now);

  /**
   * 没有发生发送的选择（{@code NOT_REQUESTED -> SIMULATED / FAILED}）。
   *
   * @return 本次是否写入成功；已有结论时返回 false
   */
  boolean recordTestDeliveryWithoutSend(String runId, String toolCallId, TestDeliveryResult result);

  /** 实际发送收尾（{@code IN_PROGRESS -> DELIVERED / FAILED / UNKNOWN}）。 */
  void settleTestDelivery(String runId, String toolCallId, TestDeliveryResult result);

  /**
   * 启动对账：把上个进程遗留的 {@code IN_PROGRESS} 投递收敛为 {@code UNKNOWN}，绝不重发。
   *
   * <p>默认实现返回 0，让只覆盖契约最小集的存储保持可用；JPA 实现覆写为条件更新。
   *
   * @return 收敛行数
   */
  default int reconcileUnfinishedDeliveries() {
    return 0;
  }
}
