package com.sableos.core.artifact;

/**
 * 产物登记、读取门禁与保留期延长端口（契约 §1）。
 *
 * <p>身份、作用域、来源实体与物理路径都由可信服务解析；HTTP 请求不能指定工作区、存储键或物理路径。
 */
public interface TemporaryArtifactRegistry {

  /**
   * 登记一个已发布到受管路径的不可变文件。
   *
   * <p>先核实文件身份（大小、SHA-256、类型、受管根），再在同一数据库事务内登记并挂接来源运行引用；事务成功后才暴露 ID。
   * 文件缺失、不是普通文件或存储键越界一律拒绝，不做「先登记后补文件」。
   *
   * @param publishArtifact 登记请求
   * @return 已登记的产物
   * @throws ArtifactStorageException 文件不在受管位置、身份不符或无法读取
   */
  TemporaryArtifact register(PublishArtifact publishArtifact);

  /**
   * 用调用方预分配的产物 ID 登记。
   *
   * <p>生产端需要在主事务提交<b>之后</b>才能登记（SQLite 写锁下不能开第二个事务），而引用行在提交前就要写入产物 ID，因此 ID 必须由生产端先用 {@link
   * ArtifactIds#newArtifactId()} 生成。ID 已存在时按存储键 / 主键冲突处理，不覆盖既有登记。
   *
   * @param publishArtifact 登记请求
   * @param artifactId 预分配的产物 ID
   * @return 已登记的产物
   * @throws ArtifactStorageException 文件不在受管位置、身份不符或无法读取
   * @throws ArtifactConflictException 产物 ID 或存储键已被占用
   */
  TemporaryArtifact register(PublishArtifact publishArtifact, String artifactId);

  /** 仅用于显示状态，不能作为读文件凭证。未登记 ID 返回 {@link ArtifactAvailability#UNAVAILABLE}。 */
  ArtifactAvailability availability(String artifactId);

  /**
   * 申请读取权：先检查归属与可用性，在同一写事务内持久化有效引用，再返回租约。
   *
   * <p>{@code CLEANUP_IN_PROGRESS} 期间拒绝授予，调用方不得自行读文件。
   */
  ArtifactAcquisition acquire(String artifactId, ArtifactReference reference);

  /** 单独持久化保护引用（业务依赖跨调用保存时使用）；不可用时返回当前可用性且不落引用。 */
  ArtifactAvailability protect(String artifactId, ArtifactReference reference);

  /** 释放保护引用；未持有视为无操作。 */
  void releaseProtection(String artifactId, ArtifactReference reference);

  /**
   * 延长单件保留期，只向后推。
   *
   * @return 是否生效；已进入删除资格、已删除或新时刻不晚于现值时返回 false
   */
  boolean extendRetention(String artifactId, java.time.Instant retainUntil, String reasonCode);
}
