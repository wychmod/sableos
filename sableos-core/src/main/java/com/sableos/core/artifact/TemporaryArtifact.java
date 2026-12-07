package com.sableos.core.artifact;

import java.time.Instant;

/**
 * 已登记的临时产物（数据模型 §2.1）。
 *
 * @param artifactId 服务端分配、不可复用的 ID
 * @param workspaceKey 工作区标识（HTTP 请求不提供）
 * @param category 类别
 * @param storageKey 类别受管根内的相对存储键
 * @param sourceRunId 来源运行
 * @param sourceObjectId 来源对象
 * @param sourceSessionId 来源会话（可为 null）
 * @param sizeBytes 发布时核实的逻辑字节数
 * @param contentSha256 发布时的 SHA-256
 * @param storageFingerprint 内部根 + 物理对象身份
 * @param publishedAt 发布时刻
 * @param retainUntil 单件延长到的时刻（可为 null）
 * @param retentionReason 延长原因码（可为 null）
 * @param status 治理状态
 * @param objectState 物理对象确认结果
 * @param version 递增版本，竞争写入的复核条件
 * @param deletedAt 确认缺失时刻（可为 null）
 * @param lastFailureCode 最近失败原因码（可为 null）
 */
public record TemporaryArtifact(
    String artifactId,
    String workspaceKey,
    ArtifactCategory category,
    String storageKey,
    String sourceRunId,
    String sourceObjectId,
    String sourceSessionId,
    long sizeBytes,
    String contentSha256,
    String storageFingerprint,
    Instant publishedAt,
    Instant retainUntil,
    String retentionReason,
    ArtifactStatus status,
    ArtifactObjectState objectState,
    long version,
    Instant deletedAt,
    String lastFailureCode) {

  /** 读取端可用性：登记状态 + 物理确认结果。 */
  public ArtifactAvailability availability() {
    if (status == null) {
      return ArtifactAvailability.UNAVAILABLE;
    }
    return switch (status) {
      case ACTIVE ->
          objectState == ArtifactObjectState.ABSENT
              ? ArtifactAvailability.EXPIRED
              : ArtifactAvailability.AVAILABLE;
      case CLAIMING_DELETE -> ArtifactAvailability.CLEANUP_IN_PROGRESS;
      case DELETED -> ArtifactAvailability.EXPIRED;
      case FAILED ->
          objectState == ArtifactObjectState.PRESENT
              ? ArtifactAvailability.AVAILABLE
              : ArtifactAvailability.UNAVAILABLE;
    };
  }
}
