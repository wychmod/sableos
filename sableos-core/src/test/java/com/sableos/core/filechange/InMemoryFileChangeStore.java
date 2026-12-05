package com.sableos.core.filechange;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * {@link FileChangeStore} 的内存实现（025 测试夹具）。
 *
 * <p>忠实复现生产语义：{@code changeSeq} 按 {@code runId} 单调递增（1 起算）、{@code updateRollbackOutcome} 原地回写。
 */
public final class InMemoryFileChangeStore implements FileChangeStore {

  private final Map<String, FileChangeRecord> records = new ConcurrentHashMap<>();
  private final Map<String, AtomicInteger> seqByRun = new ConcurrentHashMap<>();

  @Override
  public void insert(FileChangeRecord record) {
    records.put(record.changeId(), record);
  }

  @Override
  public int nextChangeSeq(String runId) {
    return seqByRun.computeIfAbsent(runId, key -> new AtomicInteger()).incrementAndGet();
  }

  @Override
  public Optional<FileChangeRecord> findById(String changeId) {
    return Optional.ofNullable(records.get(changeId));
  }

  @Override
  public List<FileChangeRecord> findByRunIdOrderBySeqAsc(String runId) {
    List<FileChangeRecord> out = new ArrayList<>();
    for (FileChangeRecord record : records.values()) {
      if (record.runId().equals(runId)) {
        out.add(record);
      }
    }
    out.sort(Comparator.comparingInt(FileChangeRecord::changeSeq));
    return List.copyOf(out);
  }

  @Override
  public List<FileChangeRecord> findByWorkspaceId(String workspaceId) {
    return records.values().stream()
        .filter(record -> workspaceId.equals(record.workspaceId()))
        .sorted(
            Comparator.comparing(FileChangeRecord::createdAt)
                .thenComparing(FileChangeRecord::changeId))
        .toList();
  }

  @Override
  public void updateRollbackOutcome(
      String changeId,
      RollbackStatus status,
      String conflictReason,
      String actualHash,
      String rolledBackBy,
      Instant rolledBackAt,
      String rollbackTraceId) {
    FileChangeRecord current = records.get(changeId);
    if (current == null) {
      return;
    }
    records.put(
        changeId,
        new FileChangeRecord(
            current.changeId(),
            current.runId(),
            current.sessionId(),
            current.workspaceId(),
            current.toolCallId(),
            current.toolName(),
            current.operationType(),
            current.attribution(),
            current.changeSeq(),
            current.requestedPath(),
            current.resolvedRealPath(),
            current.preVersion(),
            current.postVersion(),
            current.diffSha256(),
            current.diffPreview(),
            current.approvalInteractionId(),
            current.snapshotArtifactId(),
            current.snapshotPath(),
            current.protectionLevel(),
            status,
            conflictReason,
            actualHash,
            rolledBackBy,
            rolledBackAt,
            rollbackTraceId,
            current.traceId(),
            current.createdAt(),
            rolledBackAt == null ? current.updatedAt() : rolledBackAt));
  }
}
