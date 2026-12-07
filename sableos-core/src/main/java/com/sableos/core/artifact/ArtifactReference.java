package com.sableos.core.artifact;

/**
 * 有效保护引用（契约 §1、数据模型 §2.2）。
 *
 * @param kind 引用类型
 * @param referenceId 引用方标识；同一申请重放时以它幂等
 * @param ownerId 引用方主体 ID（可为 null 表示服务内部）
 */
public record ArtifactReference(ReferenceKind kind, String referenceId, String ownerId) {

  public ArtifactReference {
    if (kind == null) {
      throw new IllegalArgumentException("引用类型不能为空");
    }
    if (referenceId == null || referenceId.isBlank()) {
      throw new IllegalArgumentException("引用 ID 不能为空");
    }
  }
}
