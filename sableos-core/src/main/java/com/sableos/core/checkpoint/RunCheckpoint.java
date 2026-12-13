package com.sableos.core.checkpoint;

import java.time.Instant;

/**
 * 一份带版本的运行快照（057 FR-005）。
 *
 * <p>{@code version} 在同一 {@code runId} 内单调递增，由库层 {@code (run_id, version)} 唯一索引兜底；{@code status} 为
 * {@link CheckpointStatus#COMPLETE} 的快照是「最后一份完整快照」，写入后同一运行不再接受 {@link CheckpointStatus#RUNNING}。
 *
 * @param checkpointId 快照标识（{@code ckp_} 前缀，服务端分配）
 * @param runId 关联运行
 * @param sessionId 关联会话（冗余，供按会话列可恢复运行）
 * @param version 同一 run 内单调递增的版本号（从 1 开始）
 * @param kind 写入时机
 * @param status 完整度状态
 * @param terminalPhase 收尾阶段；非收尾快照为 null
 * @param payloadJson 已脱敏的载荷 JSON
 * @param createdAt 创建时刻
 */
public record RunCheckpoint(
    String checkpointId,
    String runId,
    String sessionId,
    long version,
    CheckpointKind kind,
    CheckpointStatus status,
    CheckpointTerminalPhase terminalPhase,
    String payloadJson,
    Instant createdAt) {

  public RunCheckpoint {
    if (version < 1L) {
      throw new IllegalArgumentException("version 必须从 1 开始");
    }
    if (kind == null) {
      throw new IllegalArgumentException("kind 不能为空");
    }
    if (status == null) {
      throw new IllegalArgumentException("status 不能为空");
    }
    if (status == CheckpointStatus.COMPLETE && terminalPhase == null) {
      throw new IllegalArgumentException("COMPLETE 快照必须带 terminalPhase");
    }
    if (status == CheckpointStatus.RUNNING && terminalPhase != null) {
      throw new IllegalArgumentException("RUNNING 快照不得带 terminalPhase");
    }
  }
}
