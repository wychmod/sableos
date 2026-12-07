package com.sableos.core.artifact;

import java.time.Instant;
import java.util.List;

/**
 * 清理批次视图（契约 §3）。
 *
 * @param cleanupRunId 批次标识
 * @param status 批次状态
 * @param executedBy 净化后的可信执行者
 * @param requestedAt 受理时刻
 * @param startedAt 开始执行时刻（未开始为 null）
 * @param finishedAt 收敛时刻（未完成为 null）
 * @param deletedCount 已确认删除的项数
 * @param alreadyAbsentCount 执行时已缺失的项数
 * @param retainedCount 复核后保留的项数
 * @param failedCount 失败项数（含未结算）
 * @param releasedBytes 经确认的逻辑释放量
 * @param items 逐项结果
 */
public record CleanupRun(
    String cleanupRunId,
    CleanupRunStatus status,
    String executedBy,
    Instant requestedAt,
    Instant startedAt,
    Instant finishedAt,
    int deletedCount,
    int alreadyAbsentCount,
    int retainedCount,
    int failedCount,
    long releasedBytes,
    List<CleanupItem> items) {

  public CleanupRun {
    items = items == null ? List.of() : List.copyOf(items);
  }

  /** 按逐项流水重算聚合，避免批次行与逐项不一致。 */
  public static CleanupRun of(
      String cleanupRunId,
      CleanupRunStatus status,
      String executedBy,
      Instant requestedAt,
      Instant startedAt,
      Instant finishedAt,
      List<CleanupItem> items) {
    int deleted = 0;
    int absent = 0;
    int retained = 0;
    int failed = 0;
    long released = 0;
    for (CleanupItem item : items) {
      switch (item.state()) {
        case DELETED:
          deleted++;
          break;
        case ALREADY_ABSENT:
          absent++;
          break;
        case RETAINED:
          retained++;
          break;
        default:
          // 失败项与未结算项一律计入失败，避免批次看起来比实际更干净。
          failed++;
          break;
      }
      released += item.releasedBytes();
    }
    return new CleanupRun(
        cleanupRunId,
        status,
        executedBy,
        requestedAt,
        startedAt,
        finishedAt,
        deleted,
        absent,
        retained,
        failed,
        released,
        items);
  }
}
