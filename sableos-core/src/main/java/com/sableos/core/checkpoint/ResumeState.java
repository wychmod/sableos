package com.sableos.core.checkpoint;

/**
 * 一次运行的可恢复状态（057 FR-016、FR-017）。
 *
 * <p>取值刻意只有三态，且 {@link #UNKNOWN} 不等于「一定能恢复」：它表示「没有确定结论，可以尝试，但恢复前必须走现场核对」。058 的核对 SPI 通过之后才真正进入恢复。
 */
public enum ResumeState {

  /** 有 COMPLETE 终态快照：已有确定结论，不提供恢复（重复执行等于重复副作用）。 */
  NOT_RESUMABLE,

  /** 最新快照仍是 RUNNING：中断时没有收尾快照，进度与在外副作用都可能不确定，需核对后恢复。 */
  UNKNOWN,

  /** 最新快照不可识别或载荷不可解析：保留记录但不提供恢复。 */
  INVALID;

  /**
   * 由最新快照推导。
   *
   * @param latest 最新快照；null（没有任何快照）时为 {@link #NOT_RESUMABLE}
   * @return 可恢复状态
   */
  public static ResumeState of(RunCheckpoint latest) {
    if (latest == null) {
      return NOT_RESUMABLE;
    }
    return latest.status() == CheckpointStatus.COMPLETE ? NOT_RESUMABLE : UNKNOWN;
  }
}
