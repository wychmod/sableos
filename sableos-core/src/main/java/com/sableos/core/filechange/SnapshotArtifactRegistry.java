package com.sableos.core.filechange;

import java.time.Instant;

/**
 * 写前快照产物的登记与保护引用端口（025）。
 *
 * <p>这是 025 侧的<b>窄端口</b>：034 的 {@code TemporaryArtifactRegistry} 落地后由适配器实现本接口，025 的提交与回退链路不需要改动。
 * 默认实现是 {@link NoOpSnapshotArtifactRegistry}（快照以磁盘文件为真相，不做保留期治理）。
 */
public interface SnapshotArtifactRegistry {

  /**
   * 登记一个 {@code TASK_SNAPSHOT} 产物。
   *
   * @return 产物 ID；实现不治理时原样返回 {@code publish.artifactId()}
   */
  String register(SnapshotPublish publish);

  /** 为回退获取受保护引用；产物已被清理或正在清理时返回不可用。 */
  SnapshotAcquisition acquire(String artifactId, SnapshotReference reference);

  /** 释放回退期间持有的保护引用。 */
  void release(String artifactId, SnapshotReference reference);

  /**
   * 登记请求。
   *
   * @param artifactId 025 侧生成的产物 ID
   * @param runId 运行标识
   * @param sessionId 会话标识
   * @param storagePath 快照文件路径
   * @param sizeBytes 快照字节数
   * @param retainUntil 建议保留到期时间
   */
  record SnapshotPublish(
      String artifactId,
      String runId,
      String sessionId,
      String storagePath,
      long sizeBytes,
      Instant retainUntil) {}

  /**
   * 保护引用。
   *
   * @param kind 引用类型，固定 {@code ROLLBACK}
   * @param referenceId 引用方标识（回退 traceId）
   * @param ownerId 引用方主体 ID
   */
  record SnapshotReference(String kind, String referenceId, String ownerId) {}

  /**
   * 获取结果。
   *
   * @param available 是否可用
   * @param reasonCode 不可用原因码（如 {@code CLEANUP_IN_PROGRESS} / {@code EXPIRED}）
   */
  record SnapshotAcquisition(boolean available, String reasonCode) {}
}
