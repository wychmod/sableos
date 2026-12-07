package com.sableos.core.artifact;

import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalContext;
import com.sableos.core.trace.TraceContext;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@link ArtifactCleanupService} 的默认实现（034 / FR-002、FR-003、FR-006）。
 *
 * <p>执行顺序固定：受理批次 → 逐项申请删除资格（事务内复核）→ 受控物理删除（事务外）→ 短事务结算。资格与逐项流水落库后才返回； 文件 I/O 绝不持有数据库连接。
 */
public final class DefaultArtifactCleanupServiceImpl implements ArtifactCleanupService {

  private static final Logger LOG =
      LoggerFactory.getLogger(DefaultArtifactCleanupServiceImpl.class);

  /** 预览默认条数（契约 §2）。 */
  public static final int DEFAULT_LIMIT = 50;

  /** 预览 / 批量上限（契约 §2、§3）。 */
  public static final int MAX_LIMIT = 100;

  private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("[A-Za-z0-9._-]{1,128}");

  private final ArtifactStore store;
  private final ArtifactFileStore fileStore;
  private final ArtifactRetentionPolicy policy;
  private final ArtifactSourceRunLookup runLookup;
  private final AccessAuthorizer accessAuthorizer;
  private final Executor executor;
  private final ArtifactCleanupGate gate;
  private final String runtimeInstanceId;

  public DefaultArtifactCleanupServiceImpl(
      ArtifactStore store,
      ArtifactFileStore fileStore,
      ArtifactRetentionPolicy policy,
      ArtifactSourceRunLookup runLookup,
      AccessAuthorizer accessAuthorizer,
      Executor executor,
      ArtifactCleanupGate gate,
      String runtimeInstanceId) {
    this.store = Objects.requireNonNull(store, "store 不能为空");
    this.fileStore = Objects.requireNonNull(fileStore, "fileStore 不能为空");
    this.policy = Objects.requireNonNull(policy, "policy 不能为空");
    this.runLookup = runLookup == null ? ArtifactSourceRunLookup.PROTECT_ALL : runLookup;
    this.accessAuthorizer = Objects.requireNonNull(accessAuthorizer, "accessAuthorizer 不能为空");
    this.executor = Objects.requireNonNull(executor, "executor 不能为空");
    this.gate = gate == null ? ArtifactCleanupGate.NONE : gate;
    this.runtimeInstanceId =
        runtimeInstanceId == null || runtimeInstanceId.isBlank()
            ? "runtime-" + java.util.UUID.randomUUID()
            : runtimeInstanceId;
  }

  @Override
  public ArtifactPreview preview(ArtifactPreviewQuery query, Principal principal) {
    accessAuthorizer.requireAdmin(principal);
    ArtifactPreviewQuery effective =
        query == null ? new ArtifactPreviewQuery(null, DEFAULT_LIMIT, null) : query;
    int limit = effective.limit();
    if (limit < 1 || limit > MAX_LIMIT) {
      throw new IllegalArgumentException("limit 必须在 1–" + MAX_LIMIT + " 之间");
    }
    ArtifactCursor cursor = ArtifactCursor.decode(effective.cursor(), effective.category());
    List<TemporaryArtifact> rows =
        store.page(
            effective.category(),
            limit + 1,
            cursor == null ? null : cursor.publishedAt(),
            cursor == null ? null : cursor.artifactId());
    boolean hasMore = rows.size() > limit;
    List<TemporaryArtifact> page = hasMore ? rows.subList(0, limit) : rows;
    Map<String, Integer> referenceCounts =
        store.countReferences(page.stream().map(TemporaryArtifact::artifactId).toList());
    Instant observedAt = policy.now();
    List<ArtifactPreviewItem> items = new ArrayList<>(page.size());
    long estimated = 0;
    for (TemporaryArtifact artifact : page) {
      int references = referenceCounts.getOrDefault(artifact.artifactId(), 0);
      boolean activeRun = isActive(artifact.sourceRunId());
      ArtifactRetentionPolicy.ArtifactEligibilityResult verdict =
          policy.evaluate(artifact, references, activeRun);
      if (verdict.eligible()) {
        estimated += artifact.sizeBytes();
      }
      items.add(
          new ArtifactPreviewItem(
              artifact.artifactId(),
              artifact.category(),
              artifact.sourceRunId(),
              artifact.sizeBytes(),
              artifact.publishedAt(),
              verdict.effectiveExpiresAt(),
              verdict.eligibility(),
              verdict.reasonCodes(),
              activeRun,
              references));
    }
    String nextCursor =
        hasMore && !page.isEmpty()
            ? new ArtifactCursor(
                    effective.category(),
                    page.get(page.size() - 1).publishedAt(),
                    page.get(page.size() - 1).artifactId())
                .encode()
            : null;
    return new ArtifactPreview(observedAt, nextCursor, estimated, items);
  }

  @Override
  public CleanupSubmitResult submit(
      CleanupSelection selection, String idempotencyKey, Principal principal) {
    Principal admin = accessAuthorizer.requireAdmin(principal);
    Objects.requireNonNull(selection, "selection 不能为空");
    if (idempotencyKey == null || !IDEMPOTENCY_KEY.matcher(idempotencyKey).matches()) {
      throw new IllegalArgumentException("Idempotency-Key 必须为 1–128 位字母、数字、点、下划线或短横线");
    }
    String digest = selection.digest();
    Optional<ArtifactStore.CleanupRunRecord> existing =
        store.findRunByIdempotency(admin.id(), idempotencyKey);
    if (existing.isPresent()) {
      ArtifactStore.CleanupRunRecord record = existing.get();
      if (!digest.equals(record.selectionDigest())) {
        throw new ArtifactConflictException("同一幂等键不能改选清理范围");
      }
      return new CleanupSubmitResult(toView(record), true);
    }
    Instant now = policy.now();
    ArtifactStore.CleanupRunRecord created;
    try {
      created =
          store.createRun(
              idempotencyKey,
              digest,
              admin.id(),
              selection.sortedIds(),
              TraceContext.traceId(),
              runtimeInstanceId,
              now);
    } catch (ArtifactConcurrentSubmitException raced) {
      // 并发同键：上一次插入已提交，新事务里重读后走重放路径（摘要不同则是冲突）。
      ArtifactStore.CleanupRunRecord record =
          store
              .findRunByIdempotency(admin.id(), idempotencyKey)
              .orElseThrow(() -> new ArtifactConflictException("同一幂等键正在被另一请求受理，请重试"));
      if (!digest.equals(record.selectionDigest())) {
        throw new ArtifactConflictException("同一幂等键不能改选清理范围");
      }
      return new CleanupSubmitResult(toView(record), true);
    }
    try {
      executor.execute(() -> execute(created.cleanupRunId(), admin));
    } catch (RejectedExecutionException rejected) {
      // 执行器已饱和或停机：撤销刚受理的批次，释放幂等键，按契约返回「服务暂不可用」。
      try {
        store.abandonRun(created.cleanupRunId());
      } catch (RuntimeException abandonFailure) {
        // 撤销失败也要按契约回 503：调用方不能用同一键重试时必须看到「暂不可用」而不是「已受理」。
        LOG.warn(
            "撤销未执行的清理批次失败: runId={} type={}",
            safe(created.cleanupRunId()),
            abandonFailure.getClass().getSimpleName());
      }
      throw new ArtifactQueueUnavailableException("清理执行器暂不可用，请稍后重试", rejected);
    }
    return new CleanupSubmitResult(toView(created), false);
  }

  @Override
  public Optional<CleanupRun> getRun(String cleanupRunId, Principal principal) {
    accessAuthorizer.requireAdmin(principal);
    if (cleanupRunId == null || cleanupRunId.isBlank()) {
      return Optional.empty();
    }
    return store.findRun(cleanupRunId).map(DefaultArtifactCleanupServiceImpl::toView);
  }

  /**
   * 启动对账（契约 §2 第 5 步）：只补记旧实例遗留状态，不再删除文件。
   *
   * <p>调用点必须在新实例开始管理同一工作区之前，且可确认上一实例的文件操作已退出。
   *
   * @return 被中断结算的批次数
   */
  public int reconcileOnStartup() {
    Instant now = policy.now();
    List<String> unfinished = store.findUnfinishedRunIds(runtimeInstanceId);
    for (String runId : unfinished) {
      store.reconcileInterruptedRun(runId, now);
    }
    for (TemporaryArtifact artifact : store.findClaiming(runtimeInstanceId)) {
      store.reconcileClaim(artifact.artifactId(), inspectForReconcile(artifact), now);
    }
    if (!unfinished.isEmpty()) {
      LOG.info("临时产物清理批次启动对账完成: interrupted={}", unfinished.size());
    }
    return unfinished.size();
  }

  // ---------- 执行 ----------

  private void execute(String cleanupRunId, Principal admin) {
    try (PrincipalContext.Scope principalScope = PrincipalContext.open(admin);
        TraceContext.Scope traceScope = TraceContext.openRoot(TraceContext.CHANNEL_WEB)) {
      store.markRunning(cleanupRunId, runtimeInstanceId, policy.now());
      ArtifactStore.CleanupRunRecord run =
          store.findRun(cleanupRunId).orElseThrow(() -> new ArtifactNotFoundException("清理批次不存在"));
      for (ArtifactStore.ItemRecord item : run.items()) {
        executeItem(cleanupRunId, item);
      }
      store.finishRun(cleanupRunId, policy.now());
    } catch (RuntimeException failure) {
      LOG.warn(
          "临时产物清理批次异常收敛: runId={} type={}", safe(cleanupRunId), failure.getClass().getSimpleName());
      store.finishRun(cleanupRunId, policy.now());
    }
  }

  private void executeItem(String cleanupRunId, ArtifactStore.ItemRecord item) {
    String artifactId = item.artifactId();
    if (item.state() != CleanupItemState.PENDING) {
      // 已完成项复用既有结果；重复请求不产生额外副作用。
      return;
    }
    gate.beforeClaim(cleanupRunId, artifactId);
    String claimToken = ArtifactIds.newClaimToken();
    ArtifactStore.ClaimOutcome claim;
    try {
      claim =
          store.claim(
              cleanupRunId,
              artifactId,
              claimToken,
              policy.now(),
              (artifact, referenceCount) ->
                  policy.evaluate(artifact, referenceCount, isActive(artifact.sourceRunId())));
    } catch (ArtifactNotFoundException vanished) {
      return;
    }
    if (!claim.claimed()) {
      return;
    }
    TemporaryArtifact artifact = claim.artifact();
    gate.beforePhysicalDelete(cleanupRunId, artifactId);
    ArtifactFileStore.DeleteOutcome outcome;
    try {
      outcome =
          fileStore.delete(
              artifact.category(),
              artifact.storageKey(),
              artifact.sizeBytes(),
              artifact.contentSha256());
    } catch (ArtifactStorageException unverified) {
      outcome = new ArtifactFileStore.DeleteOutcome(ArtifactFileStore.DeleteResult.FAILED, null);
    } catch (RuntimeException unexpected) {
      outcome = new ArtifactFileStore.DeleteOutcome(ArtifactFileStore.DeleteResult.FAILED, null);
    }
    gate.afterPhysicalDelete(cleanupRunId, artifactId);
    store.settle(settleCommand(cleanupRunId, artifact, outcome, claimToken));
  }

  private ArtifactStore.SettleCommand settleCommand(
      String cleanupRunId,
      TemporaryArtifact artifact,
      ArtifactFileStore.DeleteOutcome outcome,
      String claimToken) {
    ArtifactStore.SettleOutcome settleOutcome;
    long released;
    String reason;
    switch (outcome.result()) {
      case DELETED:
        settleOutcome = ArtifactStore.SettleOutcome.DELETED;
        released = artifact.sizeBytes();
        reason = null;
        break;
      case ALREADY_ABSENT:
        settleOutcome = ArtifactStore.SettleOutcome.ALREADY_ABSENT;
        released = 0L;
        reason = ArtifactReasonCodes.ALREADY_EXPIRED;
        break;
      default:
        reason =
            outcome.reasonCode() == null
                ? ArtifactReasonCodes.DELETE_RESULT_UNKNOWN
                : outcome.reasonCode();
        // 只有「确定未删除且原文件未被改动」才允许继续读；其余一律按结果存疑处理。
        settleOutcome =
            ArtifactReasonCodes.SANDBOX_DENIED.equals(reason)
                ? ArtifactStore.SettleOutcome.FAILED_PRESENT
                : ArtifactStore.SettleOutcome.FAILED_UNKNOWN;
        released = 0L;
        break;
    }
    return new ArtifactStore.SettleCommand(
        cleanupRunId,
        artifact.artifactId(),
        claimToken,
        settleOutcome,
        released,
        reason,
        policy.now());
  }

  /**
   * 启动对账的核实：只有「文件确实不存在」才算 {@code ABSENT}。
   *
   * <p>沙箱拒绝、路径越界、身份不符等<b>无法核实</b>的情形一律 {@code UNKNOWN}——把不可核实当成缺失会误标已删除并永久清掉生产端派生状态。
   */
  private ArtifactStore.ReconcileOutcome inspectForReconcile(TemporaryArtifact artifact) {
    Optional<ArtifactFileStore.FileFingerprint> current;
    try {
      current = fileStore.locate(artifact.category(), artifact.storageKey());
    } catch (ArtifactStorageException unverifiable) {
      return ArtifactStore.ReconcileOutcome.UNKNOWN;
    } catch (RuntimeException unverifiable) {
      return ArtifactStore.ReconcileOutcome.UNKNOWN;
    }
    if (current.isEmpty()) {
      return ArtifactStore.ReconcileOutcome.ABSENT;
    }
    ArtifactFileStore.FileFingerprint fingerprint = current.get();
    boolean intact =
        fingerprint.sizeBytes() == artifact.sizeBytes()
            && Objects.equals(fingerprint.sha256(), artifact.contentSha256());
    return intact ? ArtifactStore.ReconcileOutcome.INTACT : ArtifactStore.ReconcileOutcome.UNKNOWN;
  }

  private boolean isActive(String runId) {
    return runLookup.isActive(runId);
  }

  /** CRLF 净化（保持 replaceAll 字面形态，findsecbugs 只认这种写法）。 */
  private static String safe(String value) {
    return (value == null) ? null : value.replaceAll("[\r\n]", "_");
  }

  /** 批次视图：聚合一律按逐项流水重算。 */
  public static CleanupRun toView(ArtifactStore.CleanupRunRecord record) {
    List<CleanupItem> items =
        record.items().stream()
            .map(
                item ->
                    new CleanupItem(
                        item.artifactId(),
                        item.category(),
                        item.state(),
                        item.reasonCode(),
                        item.releasedBytes(),
                        item.finalizedAt()))
            .toList();
    return CleanupRun.of(
        record.cleanupRunId(),
        record.status(),
        record.executedBy(),
        record.requestedAt(),
        record.startedAt(),
        record.finishedAt(),
        items);
  }
}
