package com.sableos.core.memory;

/**
 * 后端写入证据核验探针（027）：供重启恢复与显式对账判定 {@code correlationId} 是否已真实落盘。
 *
 * <p><b>契约铁律</b>：只有在完整且无截断地确认后端无匹配记录时，才允许返回 {@link ProbeOutcome#NOT_FOUND}；
 * 任何网络失败、权限拒绝、配置禁用回查或远端分页截断，一律返回 {@link ProbeOutcome#INDETERMINATE}，杜绝盲目追加。
 */
public interface MemoryReconciliationProbe {

  /** 探针结论三态。 */
  enum ProbeOutcome {
    /** 后端存在带完全匹配 correlation_id 的记录。 */
    FOUND,
    /** 权威全量核查后确证不存在。 */
    NOT_FOUND,
    /** 无法确认（禁用 / 不可达 / 截断 / 错误）。 */
    INDETERMINATE
  }

  /**
   * 探针结果。
   *
   * @param outcome 结论
   * @param entryId FOUND 时的后端条目 ID
   * @param reason INDETERMINATE 时的可读原因
   */
  record ProbeResult(ProbeOutcome outcome, String entryId, String reason) {

    /** 命中既有写入。 */
    public static ProbeResult found(String entryId) {
      return new ProbeResult(ProbeOutcome.FOUND, entryId, null);
    }

    /** 权威确证未写入。 */
    public static ProbeResult notFound() {
      return new ProbeResult(ProbeOutcome.NOT_FOUND, null, null);
    }

    /** 无法确认。 */
    public static ProbeResult indeterminate(String reason) {
      return new ProbeResult(ProbeOutcome.INDETERMINATE, null, reason);
    }
  }

  /**
   * 按关联键回查后端写入证据。
   *
   * @param profileName 目标 Agent
   * @param scope 目标分区
   * @param correlationId 确定性关联键
   * @return 三态结论
   */
  ProbeResult probeByCorrelationId(String profileName, MemoryFactScope scope, String correlationId);
}
