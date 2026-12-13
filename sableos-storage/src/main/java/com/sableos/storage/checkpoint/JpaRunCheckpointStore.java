package com.sableos.storage.checkpoint;

import com.sableos.core.checkpoint.CheckpointKind;
import com.sableos.core.checkpoint.CheckpointStatus;
import com.sableos.core.checkpoint.CheckpointTerminalPhase;
import com.sableos.core.checkpoint.RunCheckpoint;
import com.sableos.core.checkpoint.RunCheckpointStore;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@link RunCheckpointStore} 的 JPA 实现（057）。
 *
 * <p><b>{@code append} 的 COMPLETE 前置检查与插入必须在同一事务内</b>：先查最新快照，再插入，否则两个并发调用可能都查到 {@code
 * RUNNING}，然后把「终态」和「过程」写反顺序。事务里用 {@link TransactionTemplate} 显式开启，而不是方法级 {@code @Transactional} ——
 * 与 {@code JpaSessionTodoStore} 同一先例，避免「首次冲突把外层事务标成 rollback-only 后再也提交不了」。
 *
 * <p>唯一约束 {@code (run_id, version)} 是最后一道屏障：版本撞车时换新事务重读一次，仍撞则放弃（返回 {@code false}）。快照写入本来就允许丢失
 * ——主路径不依赖它的返回值，只有终态 / 取消需要如实回报是否落库。
 */
public class JpaRunCheckpointStore implements RunCheckpointStore {

  /** 版本冲突后的重试次数；每次重试都在新事务里重新取版本。 */
  private static final int MAX_APPEND_RETRIES = 3;

  private final RunCheckpointRepository repository;
  private final TransactionTemplate transactionTemplate;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：仓储与事务管理器都是 Spring 注入的共享协作者，本类只调用其方法，不返回它们，也不暴露其内部集合。" + "撤销条件：新增暴露上述字段的 getter。")
  public JpaRunCheckpointStore(
      RunCheckpointRepository repository, PlatformTransactionManager transactionManager) {
    this.repository = repository;
    this.transactionTemplate = new TransactionTemplate(transactionManager);
  }

  @Override
  public boolean append(RunCheckpoint checkpoint) {
    if (checkpoint == null) {
      return false;
    }
    for (int attempt = 1; attempt <= MAX_APPEND_RETRIES; attempt++) {
      try {
        Boolean written = transactionTemplate.execute(status -> appendOnce(checkpoint));
        if (Boolean.TRUE.equals(written)) {
          return true;
        }
        return false;
      } catch (DataIntegrityViolationException | JpaSystemException conflict) {
        if (!isVersionConflict(conflict) || attempt == MAX_APPEND_RETRIES) {
          return false;
        }
      } catch (RuntimeException failure) {
        return false;
      }
    }
    return false;
  }

  /**
   * 单次事务内的追加。
   *
   * @return 真正写入返回 {@code true}；被 COMPLETE 前置规则拒绝返回 {@code false}
   */
  private boolean appendOnce(RunCheckpoint checkpoint) {
    Optional<RunCheckpointEntity> latest =
        repository.findFirstByRunIdOrderByVersionDesc(checkpoint.runId());
    if (latest.isPresent()) {
      CheckpointStatus latestStatus = CheckpointStatus.fromDb(latest.get().getStatus());
      if (latestStatus == CheckpointStatus.COMPLETE
          && checkpoint.status() != CheckpointStatus.COMPLETE) {
        // FR-013：终态快照之后不再接受任何 RUNNING 写入。
        return false;
      }
      if (latestStatus == CheckpointStatus.COMPLETE
          && checkpoint.status() == CheckpointStatus.COMPLETE) {
        // 同一运行至多一条 COMPLETE：并发的第二条终态竞争保留先到的那条。
        return false;
      }
    }
    RunCheckpointEntity entity = new RunCheckpointEntity();
    entity.setCheckpointId(checkpoint.checkpointId());
    entity.setRunId(checkpoint.runId());
    entity.setSessionId(checkpoint.sessionId());
    entity.setVersion(checkpoint.version());
    entity.setKind(checkpoint.kind().name());
    entity.setStatus(checkpoint.status().name());
    entity.setTerminalPhase(
        checkpoint.terminalPhase() == null ? null : checkpoint.terminalPhase().name());
    entity.setPayloadJson(checkpoint.payloadJson());
    entity.setCreatedAt(checkpoint.createdAt());
    repository.saveAndFlush(entity);
    return true;
  }

  @Override
  public Optional<RunCheckpoint> findLatestByRunId(String runId) {
    if (runId == null) {
      return Optional.empty();
    }
    return repository
        .findFirstByRunIdOrderByVersionDesc(runId)
        .map(JpaRunCheckpointStore::toDomain);
  }

  @Override
  public List<RunCheckpoint> findLatestBySessionId(String sessionId) {
    if (sessionId == null) {
      return List.of();
    }
    List<RunCheckpointEntity> rows = repository.findBySessionIdOrderByCreatedAtDesc(sessionId);
    Map<String, RunCheckpointEntity> latestPerRun = new LinkedHashMap<>();
    // 仓储已按 created_at DESC 排序：第一次见到某个 runId 的那条就是它的最新快照。
    for (RunCheckpointEntity row : rows) {
      latestPerRun.putIfAbsent(row.getRunId(), row);
    }
    List<RunCheckpoint> result = new ArrayList<>(latestPerRun.size());
    for (RunCheckpointEntity row : latestPerRun.values()) {
      result.add(toDomain(row));
    }
    return List.copyOf(result);
  }

  @Override
  public long nextVersion(String runId) {
    if (runId == null) {
      return 1L;
    }
    return repository
        .findFirstByRunIdOrderByVersionDesc(runId)
        .map(row -> row.getVersion() + 1L)
        .orElse(1L);
  }

  static RunCheckpoint toDomain(RunCheckpointEntity entity) {
    CheckpointKind kind = CheckpointKind.fromDb(entity.getKind());
    CheckpointStatus status = CheckpointStatus.fromDb(entity.getStatus());
    if (kind == null || status == null) {
      // 行不可识别：不猜测，交由调用方按不可恢复处理。
      throw new IllegalStateException("运行快照行不可识别：" + entity.getCheckpointId());
    }
    return new RunCheckpoint(
        entity.getCheckpointId(),
        entity.getRunId(),
        entity.getSessionId(),
        entity.getVersion(),
        kind,
        status,
        CheckpointTerminalPhase.fromDb(entity.getTerminalPhase()),
        entity.getPayloadJson(),
        entity.getCreatedAt());
  }

  @SuppressFBWarnings(
      value = "DM_CONVERT_CASE",
      justification =
          "确认误报：这里只把驱动抛出的异常文本转小写后做子串匹配，大小写折叠显式指定 Locale.ROOT，"
              + "不参与任何安全判定，也不产出用户可见文本。撤销条件：把该匹配结果用于权限或路由决策。")
  private static boolean isVersionConflict(RuntimeException failure) {
    String message =
        failure.getMessage() == null ? "" : failure.getMessage().toLowerCase(java.util.Locale.ROOT);
    return message.contains("unique")
        || message.contains("primary key")
        || message.contains("constraint");
  }
}
