package com.sableos.core.checkpoint;

import java.util.List;
import java.util.Optional;

/**
 * 运行快照的持久化端口（057 FR-005、FR-013）。
 *
 * <p>契约在 core、JPA 实现在 storage、装配在 boot —— 与 024 / 025 / 028 的同一先例。
 *
 * <p><b>{@link #append} 的条件语义是硬要求</b>：同一 {@code runId} 已有 {@link CheckpointStatus#COMPLETE} 快照时，任何
 * {@link CheckpointStatus#RUNNING} 追加都必须被拒绝（返回 {@code false} 且不写库）。这条规则防的是「终态已经写完，在途的旧快照线程
 * 才落地」——没有它，最终快照会被迟到的那一条覆盖，取消结论与恢复判定全部失真。
 */
public interface RunCheckpointStore {

  /**
   * 追加一份快照。
   *
   * @param checkpoint 待写入快照；{@code version} 由调用方按 {@link #nextVersion(String)} 取得
   * @return 是否真正写入；被 COMPLETE 前置规则或唯一约束拒绝时为 {@code false}。版本冲突时调用方必须重新取号并重建快照， 不得用同一份 {@code
   *     checkpoint} 重试
   */
  boolean append(RunCheckpoint checkpoint);

  /**
   * 读取某运行的最新快照（按 {@code version} 倒序第一条）。
   *
   * @param runId 运行标识
   * @return 最新快照；从未写入时为 {@link Optional#empty()}
   */
  Optional<RunCheckpoint> findLatestByRunId(String runId);

  /**
   * 列出某会话下所有运行的最新快照（每个 {@code runId} 至多一条），按快照创建时间倒序。
   *
   * @param sessionId 会话标识
   * @return 最新快照列表（可空表）
   */
  List<RunCheckpoint> findLatestBySessionId(String sessionId);

  /**
   * 取下一个可用版本号（同一 run 内 {@code max(version) + 1}，从 1 开始）。
   *
   * <p>只是「建议值」：并发下仍可能撞版本，由 {@code (run_id, version)} 唯一索引与调用方重试收口。
   *
   * @param runId 运行标识
   * @return 下一个版本号
   */
  default long nextVersion(String runId) {
    return findLatestByRunId(runId).map(latest -> latest.version() + 1L).orElse(1L);
  }
}
