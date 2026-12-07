package com.sableos.storage.artifact;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@code temporary_artifacts} 仓库（034）。
 *
 * <p>所有查询都带 {@code workspace_key}：一个实例只看到自身工作区。删除资格、版本推进与保留期延长都是条件更新——条件不成立时返回 0， 由调用方重读重判，从而在
 * SQLite（IMMEDIATE 事务）与 PostgreSQL（行锁）上得到同样的互斥语义。
 */
public interface TemporaryArtifactRepository
    extends JpaRepository<TemporaryArtifactEntity, String> {

  Optional<TemporaryArtifactEntity> findByWorkspaceKeyAndArtifactId(
      String workspaceKey, String artifactId);

  List<TemporaryArtifactEntity> findByWorkspaceKeyAndArtifactIdIn(
      String workspaceKey, List<String> artifactIds);

  /** 首页：类别过滤。 */
  @Query(
      "select a from TemporaryArtifactEntity a "
          + "where a.workspaceKey = :workspaceKey and a.category = :category "
          + "order by a.publishedAt desc, a.artifactId desc")
  List<TemporaryArtifactEntity> firstPageWithCategory(
      String workspaceKey, String category, Pageable pageable);

  /** 首页：不过滤类别。 */
  @Query(
      "select a from TemporaryArtifactEntity a where a.workspaceKey = :workspaceKey "
          + "order by a.publishedAt desc, a.artifactId desc")
  List<TemporaryArtifactEntity> firstPage(String workspaceKey, Pageable pageable);

  /** 续页：类别过滤，键严格小于游标。 */
  @Query(
      "select a from TemporaryArtifactEntity a "
          + "where a.workspaceKey = :workspaceKey and a.category = :category "
          + "and (a.publishedAt < :publishedBefore "
          + "     or (a.publishedAt = :publishedBefore and a.artifactId < :artifactIdBefore)) "
          + "order by a.publishedAt desc, a.artifactId desc")
  List<TemporaryArtifactEntity> pageWithCategory(
      String workspaceKey,
      String category,
      Instant publishedBefore,
      String artifactIdBefore,
      Pageable pageable);

  /** 续页：不过滤类别。 */
  @Query(
      "select a from TemporaryArtifactEntity a where a.workspaceKey = :workspaceKey "
          + "and (a.publishedAt < :publishedBefore "
          + "     or (a.publishedAt = :publishedBefore and a.artifactId < :artifactIdBefore)) "
          + "order by a.publishedAt desc, a.artifactId desc")
  List<TemporaryArtifactEntity> page(
      String workspaceKey, Instant publishedBefore, String artifactIdBefore, Pageable pageable);

  /**
   * 保护引用申请前推进版本：拿到本行的写资格，后续资格申请才会看到新版本。
   *
   * <p>除 {@code ACTIVE} 外也接受 {@code FAILED}：删除失败但原文件完好（{@code FAILED / PRESENT}）时数据模型 §3
   * 仍允许授予读取与回退引用。
   */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional(rollbackFor = Exception.class)
  @Query(
      "update TemporaryArtifactEntity a set a.version = a.version + 1, a.updatedAt = :now "
          + "where a.workspaceKey = :workspaceKey and a.artifactId = :artifactId "
          + "and a.version = :expectedVersion and a.status in ('ACTIVE', 'FAILED')")
  int bumpVersion(String workspaceKey, String artifactId, long expectedVersion, Instant now);

  /** 删除资格 CAS：只有版本与状态同时成立才写入唯一令牌。 */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional(rollbackFor = Exception.class)
  @Query(
      "update TemporaryArtifactEntity a set a.status = 'CLAIMING_DELETE', a.objectState = 'UNKNOWN', "
          + "a.claimToken = :claimToken, a.cleanupRunId = :cleanupRunId, a.claimedAt = :now, "
          + "a.version = a.version + 1, a.updatedAt = :now "
          + "where a.workspaceKey = :workspaceKey and a.artifactId = :artifactId "
          + "and a.version = :expectedVersion and a.status in ('ACTIVE', 'FAILED') "
          + "and a.objectState = 'PRESENT'")
  int claimCas(
      String workspaceKey,
      String artifactId,
      long expectedVersion,
      String claimToken,
      String cleanupRunId,
      Instant now);

  /** 只向后推的保留期延长。 */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional(rollbackFor = Exception.class)
  @Query(
      "update TemporaryArtifactEntity a set a.retainUntil = :retainUntil, "
          + "a.retentionReason = :reasonCode, a.version = a.version + 1, a.updatedAt = :now "
          + "where a.workspaceKey = :workspaceKey and a.artifactId = :artifactId "
          + "and a.status in ('ACTIVE', 'FAILED') "
          + "and (a.retainUntil is null or a.retainUntil < :retainUntil)")
  int extendRetention(
      String workspaceKey, String artifactId, Instant retainUntil, String reasonCode, Instant now);

  List<TemporaryArtifactEntity> findByWorkspaceKeyAndStatus(String workspaceKey, String status);

  /**
   * 仍处于删除资格的登记，但排除本进程实例自己受理的批次。
   *
   * <p>启动对账只处理「旧实例遗留」；把本进程活动资格一起对账会夺走仍在执行的删除。
   */
  @Query(
      "select a from TemporaryArtifactEntity a "
          + "where a.workspaceKey = :workspaceKey and a.status = 'CLAIMING_DELETE' "
          + "and (a.cleanupRunId is null or a.cleanupRunId not in ("
          + "  select r.cleanupRunId from ArtifactCleanupRunEntity r "
          + "  where r.workspaceKey = :workspaceKey and r.runtimeInstanceId = :runtimeInstanceId))")
  List<TemporaryArtifactEntity> findClaimingExcludingInstance(
      String workspaceKey, String runtimeInstanceId);
}
