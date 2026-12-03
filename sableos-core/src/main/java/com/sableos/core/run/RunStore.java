package com.sableos.core.run;

import java.time.Instant;
import java.util.Optional;

/** 运行持久化契约。终态更新必须是条件写入。 */
public interface RunStore {

  void insert(RunRecord record);

  Optional<RunRecord> findById(String runId);

  /** 仅当当前仍是 ACCEPTED 时改成 RUNNING。 */
  boolean markRunning(String runId, Instant startedAt);

  /** 单终态条件更新。仅当状态仍是 ACCEPTED、RUNNING 或 WAITING_INPUT 时返回 true。 */
  boolean transitionToTerminal(
      String runId,
      RunStatus terminalStatus,
      String terminalReason,
      String errorMessage,
      boolean partialOutputIncomplete,
      long lastSeq,
      Instant finishedAt);

  /** 记录序号水位。已经终态的行不受影响。 */
  void noteProgress(String runId, long lastSeq, boolean partialOutputIncomplete);

  /** 把上次进程留下的 ACCEPTED / RUNNING 收敛成失败。不含 WAITING_INPUT。 */
  int reconcileOrphanedRuns(Instant now, String terminalReason, String errorMessage);
}
