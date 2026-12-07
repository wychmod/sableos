package com.sableos.core.artifact;

/**
 * 生产端派生状态回写（契约 §3「生产端集成」）。
 *
 * <p>确认缺失后只更新派生关联（缓存状态 / 附件提示），绝不删除父记录、原始会话或审计。
 */
@FunctionalInterface
public interface ArtifactDerivedStateListener {

  /** 物理对象已确认缺失时调用（与登记状态同事务）。 */
  void onConfirmedAbsent(TemporaryArtifact artifact);

  /** 无生产端回写时的兜底。 */
  ArtifactDerivedStateListener NONE = artifact -> {};
}
