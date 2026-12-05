package com.sableos.core.filechange;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** core 层变更存储接口（025），由 {@code sableos-storage} 的 {@code JpaFileChangeStore} 实现。 */
public interface FileChangeStore {

  /** 插入一条变更记录。 */
  void insert(FileChangeRecord record);

  /** 取该 {@code runId} 的下一个 1-based 单调序号。 */
  int nextChangeSeq(String runId);

  Optional<FileChangeRecord> findById(String changeId);

  List<FileChangeRecord> findByRunIdOrderBySeqAsc(String runId);

  List<FileChangeRecord> findByWorkspaceId(String workspaceId);

  /** 回写回退结果（状态、冲突原因、实盘哈希、操作者、时间与链路）。 */
  void updateRollbackOutcome(
      String changeId,
      RollbackStatus status,
      String conflictReason,
      String actualHash,
      String rolledBackBy,
      Instant rolledBackAt,
      String rollbackTraceId);
}
