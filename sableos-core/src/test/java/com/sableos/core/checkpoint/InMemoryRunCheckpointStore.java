package com.sableos.core.checkpoint;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 057 测试用快照存储。
 *
 * <p>把「COMPLETE 之后拒绝 RUNNING」「同一运行至多一条 COMPLETE」这两条条件语义按真实适配器的口径实现——否则「旧快照不得覆盖终态」 这类断言的绿只能说明桩太宽松。
 */
final class InMemoryRunCheckpointStore implements RunCheckpointStore {

  private final List<RunCheckpoint> rows = new ArrayList<>();

  @Override
  public synchronized boolean append(RunCheckpoint checkpoint) {
    Optional<RunCheckpoint> latest =
        latestFor(checkpoint.runId()).stream()
            .max(java.util.Comparator.comparingLong(RunCheckpoint::version));
    if (latest.isPresent()) {
      CheckpointStatus latestStatus = latest.get().status();
      if (latestStatus == CheckpointStatus.COMPLETE
          && checkpoint.status() != CheckpointStatus.COMPLETE) {
        return false;
      }
      if (latestStatus == CheckpointStatus.COMPLETE
          && checkpoint.status() == CheckpointStatus.COMPLETE) {
        return false;
      }
      if (checkpoint.version() <= latest.get().version()) {
        // 版本撞车：真实适配器靠唯一索引拒绝后重试，这里直接拒绝
        return false;
      }
    }
    rows.add(checkpoint);
    return true;
  }

  @Override
  public synchronized Optional<RunCheckpoint> findLatestByRunId(String runId) {
    return latestFor(runId).stream()
        .max(java.util.Comparator.comparingLong(RunCheckpoint::version));
  }

  @Override
  public synchronized List<RunCheckpoint> findLatestBySessionId(String sessionId) {
    Map<String, RunCheckpoint> latestPerRun = new LinkedHashMap<>();
    for (RunCheckpoint row : rows) {
      if (!row.sessionId().equals(sessionId)) {
        continue;
      }
      latestPerRun.merge(
          row.runId(), row, (left, right) -> left.version() >= right.version() ? left : right);
    }
    return latestPerRun.values().stream()
        .sorted(java.util.Comparator.comparing((RunCheckpoint row) -> row.createdAt()).reversed())
        .toList();
  }

  synchronized List<RunCheckpoint> all() {
    return List.copyOf(rows);
  }

  private List<RunCheckpoint> latestFor(String runId) {
    List<RunCheckpoint> matched = new ArrayList<>();
    for (RunCheckpoint row : rows) {
      if (row.runId().equals(runId)) {
        matched.add(row);
      }
    }
    return matched;
  }
}
