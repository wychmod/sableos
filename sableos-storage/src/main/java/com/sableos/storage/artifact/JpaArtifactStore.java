package com.sableos.storage.artifact;

import com.sableos.core.artifact.ArtifactAvailability;
import com.sableos.core.artifact.ArtifactCategory;
import com.sableos.core.artifact.ArtifactConcurrentSubmitException;
import com.sableos.core.artifact.ArtifactConflictException;
import com.sableos.core.artifact.ArtifactDerivedStateListener;
import com.sableos.core.artifact.ArtifactIds;
import com.sableos.core.artifact.ArtifactNotFoundException;
import com.sableos.core.artifact.ArtifactObjectState;
import com.sableos.core.artifact.ArtifactReference;
import com.sableos.core.artifact.ArtifactRetentionPolicy;
import com.sableos.core.artifact.ArtifactStatus;
import com.sableos.core.artifact.ArtifactStore;
import com.sableos.core.artifact.CleanupItemState;
import com.sableos.core.artifact.CleanupRunStatus;
import com.sableos.core.artifact.ReferenceKind;
import com.sableos.core.artifact.TemporaryArtifact;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link ArtifactStore} 的 JPA 实现（034 / 数据模型 §2）。
 *
 * <p><b>互斥点只有一个</b>：登记行的 {@code version}。保护引用申请与保留期延长先对该行做条件版本推进，删除资格再用 {@code status + version}
 * 做条件更新；两种操作因此互相排斥，且不需要数据库行锁（SQLite 用 IMMEDIATE 事务，PostgreSQL 用 条件更新的行锁）。
 *
 * <p><b>文件 I/O 不在事务内</b>：本类只落库，删除由核心服务在资格提交后执行，再回到本类结算。
 */
public class JpaArtifactStore implements ArtifactStore {

  private static final int CAS_ATTEMPTS = 5;

  private final TemporaryArtifactRepository artifacts;
  private final ArtifactProtectedReferenceRepository references;
  private final ArtifactCleanupRunRepository runs;
  private final ArtifactCleanupItemRepository items;
  private final ArtifactDerivedStateListener derivedStateListener;
  private final String workspaceKey;
  private final String runtimeInstanceId;
  private final Clock clock;

  @SuppressFBWarnings(
      value = "CT_CONSTRUCTOR_THROW",
      justification =
          "确认误报：构造器只在必填协作者缺失（编程错误）时抛 IllegalArgumentException；"
              + "本类必须可被 Spring 的 CGLIB 事务代理子类化，故不能声明 final。"
              + "撤销条件：改为接口代理或把依赖校验移出构造器。")
  public JpaArtifactStore(
      TemporaryArtifactRepository artifacts,
      ArtifactProtectedReferenceRepository references,
      ArtifactCleanupRunRepository runs,
      ArtifactCleanupItemRepository items,
      ArtifactDerivedStateListener derivedStateListener,
      String workspaceKey,
      String runtimeInstanceId,
      Clock clock) {
    this.artifacts = Objects.requireNonNull(artifacts, "artifacts 不能为空");
    this.references = Objects.requireNonNull(references, "references 不能为空");
    this.runs = Objects.requireNonNull(runs, "runs 不能为空");
    this.items = Objects.requireNonNull(items, "items 不能为空");
    this.derivedStateListener =
        derivedStateListener == null ? ArtifactDerivedStateListener.NONE : derivedStateListener;
    if (workspaceKey == null || workspaceKey.isBlank()) {
      throw new IllegalArgumentException("workspaceKey 不能为空");
    }
    this.workspaceKey = workspaceKey;
    this.runtimeInstanceId = runtimeInstanceId;
    this.clock = clock == null ? Clock.systemUTC() : clock;
  }

  // ---------- 登记与读取 ----------

  @Override
  @Transactional(rollbackFor = Exception.class)
  public TemporaryArtifact insert(
      TemporaryArtifact draft, List<ArtifactReference> initialReferences) {
    TemporaryArtifactEntity entity = new TemporaryArtifactEntity();
    entity.setArtifactId(draft.artifactId());
    entity.setWorkspaceKey(workspaceKey);
    entity.setCategory(draft.category().name());
    entity.setStorageKey(draft.storageKey());
    entity.setSourceRunId(draft.sourceRunId());
    entity.setSourceObjectId(draft.sourceObjectId());
    entity.setSourceSessionId(draft.sourceSessionId());
    entity.setSizeBytes(draft.sizeBytes());
    entity.setContentSha256(draft.contentSha256());
    entity.setStorageFingerprint(draft.storageFingerprint());
    entity.setPublishedAt(draft.publishedAt());
    entity.setRetainUntil(draft.retainUntil());
    entity.setRetentionReason(draft.retentionReason());
    entity.setStatus(ArtifactStatus.ACTIVE.name());
    entity.setObjectState(ArtifactObjectState.PRESENT.name());
    entity.setVersion(0L);
    entity.setUpdatedAt(draft.publishedAt());
    try {
      artifacts.saveAndFlush(entity);
    } catch (org.springframework.dao.DataAccessException duplicate) {
      if (!isConstraintViolation(duplicate)) {
        throw duplicate;
      }
      // 同一存储键在生命周期内只能登记一次：重建必须用新存储键与新 ID。
      throw new ArtifactConflictException("该存储键已登记，重建请使用新的存储键");
    }
    if (initialReferences != null) {
      for (ArtifactReference reference : initialReferences) {
        references.saveAndFlush(referenceEntity(draft.artifactId(), reference));
      }
    }
    return toRecord(entity);
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<TemporaryArtifact> find(String artifactId) {
    if (artifactId == null || artifactId.isBlank()) {
      return Optional.empty();
    }
    return artifacts
        .findByWorkspaceKeyAndArtifactId(workspaceKey, artifactId)
        .map(JpaArtifactStore::toRecord);
  }

  @Override
  @Transactional(readOnly = true)
  public List<TemporaryArtifact> page(
      ArtifactCategory category, int limit, Instant publishedBefore, String artifactIdBefore) {
    PageRequest pageRequest = PageRequest.of(0, limit);
    List<TemporaryArtifactEntity> found;
    if (publishedBefore == null || artifactIdBefore == null) {
      found =
          category == null
              ? artifacts.firstPage(workspaceKey, pageRequest)
              : artifacts.firstPageWithCategory(workspaceKey, category.name(), pageRequest);
    } else {
      found =
          category == null
              ? artifacts.page(workspaceKey, publishedBefore, artifactIdBefore, pageRequest)
              : artifacts.pageWithCategory(
                  workspaceKey, category.name(), publishedBefore, artifactIdBefore, pageRequest);
    }
    return found.stream().map(JpaArtifactStore::toRecord).toList();
  }

  @Override
  @Transactional(readOnly = true)
  public int countReferences(String artifactId) {
    if (artifactId == null || artifactId.isBlank()) {
      return 0;
    }
    return (int) references.countByIdWorkspaceKeyAndIdArtifactId(workspaceKey, artifactId);
  }

  @Override
  @Transactional(readOnly = true)
  public Map<String, Integer> countReferences(List<String> artifactIds) {
    if (artifactIds == null || artifactIds.isEmpty()) {
      return Map.of();
    }
    Map<String, Integer> counts = new HashMap<>(artifactIds.size());
    for (Object[] row : references.countByArtifactIds(workspaceKey, artifactIds)) {
      counts.put((String) row[0], ((Number) row[1]).intValue());
    }
    return counts;
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public ProtectResult protect(String artifactId, ArtifactReference reference, Instant now) {
    if (artifactId == null || artifactId.isBlank()) {
      return new ProtectResult(ArtifactAvailability.UNAVAILABLE, false);
    }
    for (int attempt = 0; attempt < CAS_ATTEMPTS; attempt++) {
      Optional<TemporaryArtifactEntity> found =
          artifacts.findByWorkspaceKeyAndArtifactId(workspaceKey, artifactId);
      if (found.isEmpty()) {
        return new ProtectResult(ArtifactAvailability.UNAVAILABLE, false);
      }
      TemporaryArtifactEntity entity = found.get();
      TemporaryArtifact current = toRecord(entity);
      ArtifactAvailability availability = current.availability();
      if (availability != ArtifactAvailability.AVAILABLE) {
        // 删除资格已成立：宁可拒绝新的读取，也不留下悬空引用。
        return new ProtectResult(availability, false);
      }
      boolean exists =
          references
              .findById(
                  new ArtifactProtectedReferenceEntity.Key(
                      workspaceKey, artifactId, reference.referenceId()))
              .isPresent();
      if (exists) {
        return new ProtectResult(ArtifactAvailability.AVAILABLE, true);
      }
      if (artifacts.bumpVersion(workspaceKey, artifactId, entity.getVersion(), now) == 1) {
        // 已持有引用在上面直接返回：拿到本轮 CAS 后另一并发申请不可能再插入同一主键，
        // 因此这里不做「吞掉唯一约束异常」的处理——吞掉会让事务变成 rollback-only，提交时反而 500。
        references.saveAndFlush(referenceEntity(artifactId, reference));
        return new ProtectResult(ArtifactAvailability.AVAILABLE, true);
      }
    }
    return new ProtectResult(ArtifactAvailability.UNAVAILABLE, false);
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public void release(String artifactId, ArtifactReference reference) {
    if (artifactId == null || artifactId.isBlank() || reference == null) {
      return;
    }
    references.deleteReference(workspaceKey, artifactId, reference.referenceId());
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public boolean extend(String artifactId, Instant retainUntil, String reasonCode, Instant now) {
    if (artifactId == null || artifactId.isBlank() || retainUntil == null) {
      return false;
    }
    return artifacts.extendRetention(workspaceKey, artifactId, retainUntil, reasonCode, now) == 1;
  }

  // ---------- 清理批次 ----------

  @Override
  @Transactional(rollbackFor = Exception.class)
  public CleanupRunRecord createRun(
      String idempotencyKey,
      String selectionDigest,
      String actor,
      List<String> artifactIds,
      String traceId,
      String runtimeInstanceId,
      Instant now) {
    List<TemporaryArtifactEntity> selected =
        artifacts.findByWorkspaceKeyAndArtifactIdIn(workspaceKey, artifactIds);
    if (selected.size() != artifactIds.size()) {
      throw new ArtifactNotFoundException("部分所选产物不在当前工作区");
    }
    ArtifactCleanupRunEntity run = new ArtifactCleanupRunEntity();
    run.setCleanupRunId(ArtifactIds.newCleanupRunId());
    run.setWorkspaceKey(workspaceKey);
    run.setStatus(CleanupRunStatus.QUEUED.name());
    run.setExecutedBy(actor);
    run.setIdempotencyKey(idempotencyKey);
    run.setSelectionDigest(selectionDigest);
    run.setTraceId(traceId);
    run.setRuntimeInstanceId(runtimeInstanceId);
    run.setRequestedAt(now);
    try {
      runs.saveAndFlush(run);
    } catch (org.springframework.dao.DataAccessException duplicate) {
      if (!isConstraintViolation(duplicate)) {
        throw duplicate;
      }
      // 约束冲突已把本事务标成回滚态（PostgreSQL 下后续查询会直接失败）：
      // 抛出专用异常，由调用方在新事务里重读原批次，绝不在这里回查。
      throw new ArtifactConcurrentSubmitException("同一幂等键并发提交", duplicate);
    }
    Map<String, TemporaryArtifactEntity> byId = new LinkedHashMap<>();
    for (TemporaryArtifactEntity entity : selected) {
      byId.put(entity.getArtifactId(), entity);
    }
    for (String artifactId : artifactIds) {
      TemporaryArtifactEntity artifact = byId.get(artifactId);
      if (artifact == null) {
        throw new ArtifactNotFoundException("部分所选产物不在当前工作区");
      }
      items.save(
          ArtifactCleanupItemEntity.of(
              workspaceKey,
              run.getCleanupRunId(),
              artifactId,
              artifact.getCategory(),
              artifact.getSizeBytes()));
    }
    items.flush();
    return toRunRecord(run);
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<CleanupRunRecord> findRun(String cleanupRunId) {
    if (cleanupRunId == null || cleanupRunId.isBlank()) {
      return Optional.empty();
    }
    return runs.findByWorkspaceKeyAndCleanupRunId(workspaceKey, cleanupRunId)
        .map(this::toRunRecord);
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<CleanupRunRecord> findRunByIdempotency(String actor, String idempotencyKey) {
    if (actor == null || actor.isBlank() || idempotencyKey == null || idempotencyKey.isBlank()) {
      return Optional.empty();
    }
    return runs.findByWorkspaceKeyAndExecutedByAndIdempotencyKey(
            workspaceKey, actor, idempotencyKey)
        .map(this::toRunRecord);
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public boolean markRunning(String cleanupRunId, String instanceId, Instant now) {
    return runs.findByWorkspaceKeyAndCleanupRunId(workspaceKey, cleanupRunId)
        .filter(run -> CleanupRunStatus.QUEUED.name().equals(run.getStatus()))
        .map(
            run -> {
              run.setStatus(CleanupRunStatus.RUNNING.name());
              run.setStartedAt(now);
              run.setRuntimeInstanceId(instanceId);
              runs.save(run);
              return true;
            })
        .orElse(false);
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public ClaimOutcome claim(
      String cleanupRunId,
      String artifactId,
      String claimToken,
      Instant now,
      ClaimEvaluator evaluator) {
    ArtifactCleanupItemEntity item =
        items
            .findByIdWorkspaceKeyAndIdCleanupRunIdAndIdArtifactId(
                workspaceKey, cleanupRunId, artifactId)
            .orElseThrow(() -> new ArtifactNotFoundException("清理项不存在"));
    if (!CleanupItemState.PENDING.name().equals(item.getState())) {
      // 已完成（含重放）的项直接复用结果，不再触碰登记。
      return new ClaimOutcome(false, item.getReasonCode(), null);
    }
    for (int attempt = 0; attempt < CAS_ATTEMPTS; attempt++) {
      Optional<TemporaryArtifactEntity> found =
          artifacts.findByWorkspaceKeyAndArtifactId(workspaceKey, artifactId);
      if (found.isEmpty()) {
        retain(item, com.sableos.core.artifact.ArtifactReasonCodes.SCOPE_UNVERIFIED, now);
        return new ClaimOutcome(false, item.getReasonCode(), null);
      }
      TemporaryArtifactEntity entity = found.get();
      TemporaryArtifact current = toRecord(entity);
      int referenceCount =
          (int) references.countByIdWorkspaceKeyAndIdArtifactId(workspaceKey, artifactId);
      ArtifactRetentionPolicy.ArtifactEligibilityResult verdict =
          evaluator.evaluate(current, referenceCount);
      if (!verdict.eligible()) {
        retain(item, verdict.primaryReason(), now);
        return new ClaimOutcome(false, item.getReasonCode(), current);
      }
      if (artifacts.claimCas(
              workspaceKey, artifactId, entity.getVersion(), claimToken, cleanupRunId, now)
          == 1) {
        item.setState(CleanupItemState.CLAIMED.name());
        item.setClaimToken(claimToken);
        item.setReasonCode(null);
        items.saveAndFlush(item);
        return new ClaimOutcome(true, null, current);
      }
      // 版本被并发推进（新增引用 / 延长 / 另一次清理）：重读重判。
    }
    retain(item, com.sableos.core.artifact.ArtifactReasonCodes.CLEANUP_IN_PROGRESS, now);
    return new ClaimOutcome(false, item.getReasonCode(), null);
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public void settle(SettleCommand command) {
    ArtifactCleanupItemEntity item =
        items
            .findByIdWorkspaceKeyAndIdCleanupRunIdAndIdArtifactId(
                workspaceKey, command.cleanupRunId(), command.artifactId())
            .orElse(null);
    if (item == null || !CleanupItemState.CLAIMED.name().equals(item.getState())) {
      return;
    }
    Optional<TemporaryArtifactEntity> found =
        artifacts.findByWorkspaceKeyAndArtifactId(workspaceKey, command.artifactId());
    if (found.isEmpty()) {
      return;
    }
    TemporaryArtifactEntity entity = found.get();
    if (command.claimToken() != null
        && !Objects.equals(entity.getClaimToken(), command.claimToken())) {
      // 资格已被启动对账或后续批次接管：本次结算不再生效。
      return;
    }
    switch (command.outcome()) {
      case DELETED:
        entity.setStatus(ArtifactStatus.DELETED.name());
        entity.setObjectState(ArtifactObjectState.ABSENT.name());
        entity.setDeletedAt(command.now());
        entity.setClaimToken(null);
        item.setState(CleanupItemState.DELETED.name());
        item.setReleasedBytes(command.releasedBytes());
        break;
      case ALREADY_ABSENT:
        entity.setStatus(ArtifactStatus.DELETED.name());
        entity.setObjectState(ArtifactObjectState.ABSENT.name());
        entity.setDeletedAt(command.now());
        entity.setClaimToken(null);
        item.setState(CleanupItemState.ALREADY_ABSENT.name());
        item.setReleasedBytes(0L);
        break;
      case FAILED_PRESENT:
        entity.setStatus(ArtifactStatus.FAILED.name());
        entity.setObjectState(ArtifactObjectState.PRESENT.name());
        entity.setClaimToken(null);
        entity.setLastFailureCode(command.reasonCode());
        item.setState(CleanupItemState.FAILED.name());
        item.setReleasedBytes(0L);
        break;
      default:
        entity.setStatus(ArtifactStatus.FAILED.name());
        entity.setObjectState(ArtifactObjectState.UNKNOWN.name());
        entity.setClaimToken(null);
        entity.setLastFailureCode(command.reasonCode());
        item.setState(CleanupItemState.FAILED.name());
        item.setReleasedBytes(0L);
        break;
    }
    entity.setCleanupRunId(command.cleanupRunId());
    entity.setVersion(entity.getVersion() + 1);
    entity.setUpdatedAt(command.now());
    artifacts.saveAndFlush(entity);
    item.setReasonCode(command.reasonCode());
    item.setFinalizedAt(command.now());
    items.saveAndFlush(item);
    if (command.outcome() == SettleOutcome.DELETED
        || command.outcome() == SettleOutcome.ALREADY_ABSENT) {
      // 生产端派生状态与登记状态同事务：只更新派生关联，绝不删除父记录。
      derivedStateListener.onConfirmedAbsent(toRecord(entity));
    }
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public void finishRun(String cleanupRunId, Instant now) {
    runs.findByWorkspaceKeyAndCleanupRunId(workspaceKey, cleanupRunId)
        .ifPresent(
            run -> {
              // 不因批次已终态而跳过：启动对账可能在其后补记逐项结果，批次状态必须按流水重算。
              List<ArtifactCleanupItemEntity> rows =
                  items.findByIdWorkspaceKeyAndIdCleanupRunIdOrderByIdArtifactIdAsc(
                      workspaceKey, cleanupRunId);
              int failed = 0;
              int settled = 0;
              for (ArtifactCleanupItemEntity row : rows) {
                CleanupItemState state = CleanupItemState.valueOf(row.getState());
                switch (state) {
                  case FAILED:
                  case PENDING:
                  case CLAIMED:
                    failed++;
                    break;
                  default:
                    settled++;
                    break;
                }
              }
              CleanupRunStatus status;
              if (failed == 0) {
                status = CleanupRunStatus.COMPLETED;
              } else if (settled > 0) {
                status = CleanupRunStatus.PARTIAL_FAILED;
              } else {
                status = CleanupRunStatus.FAILED;
              }
              run.setStatus(status.name());
              run.setFinishedAt(now);
              runs.saveAndFlush(run);
            });
  }

  @Override
  @Transactional(readOnly = true)
  public List<String> findUnfinishedRunIds(String runtimeInstanceId) {
    return runs
        .findByWorkspaceKeyAndStatusInOrderByRequestedAtAsc(
            workspaceKey, List.of(CleanupRunStatus.QUEUED.name(), CleanupRunStatus.RUNNING.name()))
        .stream()
        // 本进程自己受理的批次不参与启动对账：否则会把活动资格当成崩溃遗留夺走。
        .filter(
            run ->
                runtimeInstanceId == null || !runtimeInstanceId.equals(run.getRuntimeInstanceId()))
        .map(ArtifactCleanupRunEntity::getCleanupRunId)
        .toList();
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public void abandonRun(String cleanupRunId) {
    if (cleanupRunId == null || cleanupRunId.isBlank()) {
      return;
    }
    runs.findByWorkspaceKeyAndCleanupRunId(workspaceKey, cleanupRunId)
        .filter(run -> CleanupRunStatus.QUEUED.name().equals(run.getStatus()))
        .ifPresent(
            run -> {
              items.deleteByIdWorkspaceKeyAndIdCleanupRunId(workspaceKey, cleanupRunId);
              runs.delete(run);
            });
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public void reconcileInterruptedRun(String cleanupRunId, Instant now) {
    List<ArtifactCleanupItemEntity> rows =
        items.findByIdWorkspaceKeyAndIdCleanupRunIdOrderByIdArtifactIdAsc(
            workspaceKey, cleanupRunId);
    int interrupted = 0;
    for (ArtifactCleanupItemEntity row : rows) {
      if (CleanupItemState.PENDING.name().equals(row.getState())) {
        row.setState(CleanupItemState.RETAINED.name());
        row.setReasonCode(com.sableos.core.artifact.ArtifactReasonCodes.RESTART_INTERRUPTED);
        row.setFinalizedAt(now);
        items.save(row);
        interrupted++;
      }
    }
    items.flush();
    finishRun(cleanupRunId, now);
    if (interrupted > 0) {
      // 有未执行项被保留：批次按「中断」结算，不冒充正常完成。
      runs.findByWorkspaceKeyAndCleanupRunId(workspaceKey, cleanupRunId)
          .ifPresent(
              run -> {
                run.setStatus(CleanupRunStatus.PARTIAL_FAILED.name());
                run.setFinishedAt(now);
                runs.saveAndFlush(run);
              });
    }
  }

  @Override
  @Transactional(readOnly = true)
  public List<TemporaryArtifact> findClaiming(String runtimeInstanceId) {
    List<TemporaryArtifactEntity> rows =
        runtimeInstanceId == null
            ? artifacts.findByWorkspaceKeyAndStatus(
                workspaceKey, ArtifactStatus.CLAIMING_DELETE.name())
            : artifacts.findClaimingExcludingInstance(workspaceKey, runtimeInstanceId);
    return rows.stream().map(JpaArtifactStore::toRecord).toList();
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public void reconcileClaim(String artifactId, ReconcileOutcome outcome, Instant now) {
    Optional<TemporaryArtifactEntity> found =
        artifacts.findByWorkspaceKeyAndArtifactId(workspaceKey, artifactId);
    if (found.isEmpty()) {
      return;
    }
    TemporaryArtifactEntity entity = found.get();
    if (!ArtifactStatus.CLAIMING_DELETE.name().equals(entity.getStatus())) {
      return;
    }
    String reason;
    switch (outcome) {
      case ABSENT:
        entity.setStatus(ArtifactStatus.DELETED.name());
        entity.setObjectState(ArtifactObjectState.ABSENT.name());
        entity.setDeletedAt(now);
        reason = com.sableos.core.artifact.ArtifactReasonCodes.ALREADY_EXPIRED;
        break;
      case INTACT:
        entity.setStatus(ArtifactStatus.FAILED.name());
        entity.setObjectState(ArtifactObjectState.PRESENT.name());
        entity.setLastFailureCode(
            com.sableos.core.artifact.ArtifactReasonCodes.RESTART_INTERRUPTED);
        reason = com.sableos.core.artifact.ArtifactReasonCodes.RESTART_INTERRUPTED;
        break;
      default:
        entity.setStatus(ArtifactStatus.FAILED.name());
        entity.setObjectState(ArtifactObjectState.UNKNOWN.name());
        entity.setLastFailureCode(com.sableos.core.artifact.ArtifactReasonCodes.STORAGE_UNVERIFIED);
        reason = com.sableos.core.artifact.ArtifactReasonCodes.STORAGE_UNVERIFIED;
        break;
    }
    String cleanupRunId = entity.getCleanupRunId();
    entity.setClaimToken(null);
    entity.setVersion(entity.getVersion() + 1);
    entity.setUpdatedAt(now);
    artifacts.saveAndFlush(entity);
    if (outcome == ReconcileOutcome.ABSENT) {
      // 与正常结算同口径：确认缺失后回写生产端派生状态（不删父记录）。
      derivedStateListener.onConfirmedAbsent(toRecord(entity));
    }
    if (cleanupRunId != null) {
      items
          .findByIdWorkspaceKeyAndIdCleanupRunIdAndIdArtifactId(
              workspaceKey, cleanupRunId, artifactId)
          .filter(row -> CleanupItemState.CLAIMED.name().equals(row.getState()))
          .ifPresent(
              row -> {
                row.setState(
                    (outcome == ReconcileOutcome.ABSENT
                            ? CleanupItemState.ALREADY_ABSENT
                            : CleanupItemState.FAILED)
                        .name());
                row.setReasonCode(reason);
                row.setReleasedBytes(0L);
                row.setFinalizedAt(now);
                items.saveAndFlush(row);
              });
      // 不在这里复算批次状态：中断批次由 reconcileInterruptedRun 结算，
      // 补记「文件其实已删」不能把「因崩溃中断」洗成 COMPLETED。
    }
  }

  /** 唯一约束冲突判定：Spring 的翻译结果在不同数据库 / 方言下不总是 DataIntegrityViolationException。 */
  private static boolean isConstraintViolation(Throwable failure) {
    Throwable current = failure;
    while (current != null) {
      if (isConstraintFailure(current)) {
        return true;
      }
      current = current.getCause();
    }
    return false;
  }

  private static boolean isConstraintFailure(Throwable current) {
    if (current instanceof java.sql.SQLIntegrityConstraintViolationException
        || current instanceof org.hibernate.exception.ConstraintViolationException) {
      return true;
    }
    String message = current.getMessage();
    if (message == null) {
      return false;
    }
    return message.contains("UNIQUE constraint") || message.contains("duplicate key");
  }

  // ---------- 映射 ----------

  private void retain(ArtifactCleanupItemEntity item, String reason, Instant now) {
    item.setState(CleanupItemState.RETAINED.name());
    item.setReasonCode(reason);
    item.setReleasedBytes(0L);
    item.setFinalizedAt(now);
    items.saveAndFlush(item);
  }

  private ArtifactProtectedReferenceEntity referenceEntity(
      String artifactId, ArtifactReference reference) {
    boolean processScoped =
        reference.kind() == ReferenceKind.READ || reference.kind() == ReferenceKind.ROLLBACK;
    return ArtifactProtectedReferenceEntity.of(
        workspaceKey,
        artifactId,
        reference.referenceId(),
        reference.kind().name(),
        reference.ownerId(),
        Instant.now(clock),
        processScoped ? runtimeInstanceId : null);
  }

  private CleanupRunRecord toRunRecord(ArtifactCleanupRunEntity run) {
    List<ItemRecord> rows =
        items
            .findByIdWorkspaceKeyAndIdCleanupRunIdOrderByIdArtifactIdAsc(
                workspaceKey, run.getCleanupRunId())
            .stream()
            .map(
                item ->
                    new ItemRecord(
                        item.getArtifactId(),
                        ArtifactCategory.valueOf(item.getCategory()),
                        CleanupItemState.valueOf(item.getState()),
                        item.getReasonCode(),
                        item.getRequestedSizeBytes(),
                        item.getReleasedBytes(),
                        item.getFinalizedAt(),
                        item.getClaimToken()))
            .toList();
    return new CleanupRunRecord(
        run.getCleanupRunId(),
        CleanupRunStatus.valueOf(run.getStatus()),
        run.getExecutedBy(),
        run.getIdempotencyKey(),
        run.getSelectionDigest(),
        run.getTraceId(),
        run.getRuntimeInstanceId(),
        run.getRequestedAt(),
        run.getStartedAt(),
        run.getFinishedAt(),
        new ArrayList<>(rows));
  }

  static TemporaryArtifact toRecord(TemporaryArtifactEntity entity) {
    return new TemporaryArtifact(
        entity.getArtifactId(),
        entity.getWorkspaceKey(),
        ArtifactCategory.valueOf(entity.getCategory()),
        entity.getStorageKey(),
        entity.getSourceRunId(),
        entity.getSourceObjectId(),
        entity.getSourceSessionId(),
        entity.getSizeBytes(),
        entity.getContentSha256(),
        entity.getStorageFingerprint(),
        entity.getPublishedAt(),
        entity.getRetainUntil(),
        entity.getRetentionReason(),
        ArtifactStatus.valueOf(entity.getStatus()),
        ArtifactObjectState.valueOf(entity.getObjectState()),
        entity.getVersion(),
        entity.getDeletedAt(),
        entity.getLastFailureCode());
  }

  /** 供装配层引用的工作区键。 */
  public String workspaceKey() {
    return workspaceKey;
  }
}
