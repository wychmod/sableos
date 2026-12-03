package com.sableos.core.run;

import java.time.Instant;
import java.util.List;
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

  /** 022：条件更新 RUNNING -> WAITING_INPUT，并保存等待请求与挂起快照。 */
  default boolean markWaiting(
      String runId,
      String waitingRequestId,
      String suspendedStateJson,
      long lastSeq,
      Instant updatedAt) {
    return false;
  }

  /** 022：条件更新 WAITING_INPUT -> RUNNING，清等待列并刷新本段活动截止时间。 */
  default boolean resumeFromWaiting(
      String runId,
      String expectedWaitingRequestId,
      Instant newSegmentDeadlineAt,
      Instant updatedAt) {
    return false;
  }

  /** 022：查指定会话当前是否处于 WAITING_INPUT。 */
  default Optional<RunRecord> findWaitingBySessionId(String sessionId) {
    return Optional.empty();
  }

  /** 022：启动期查所有 WAITING_INPUT 运行。 */
  default List<RunRecord> findAllWaiting() {
    return List.of();
  }
}
