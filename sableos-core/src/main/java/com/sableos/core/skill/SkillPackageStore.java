package com.sableos.core.skill;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Skill 包登记持久化端口（028）。实现落在 {@code sableos-storage} 的 {@code JpaSkillPackageStore}。
 *
 * <p>库级另有 {@code (name, version)} 唯一与「同一 name 至多一个 ACTIVE」的部分唯一索引兜底。
 */
public interface SkillPackageStore {

  /** 插入或更新一条登记。 */
  SkillPackage save(SkillPackage skillPackage);

  /** 按名取当前生效版本。 */
  Optional<SkillPackage> findActiveByName(String name);

  /** 按名与版本查。 */
  Optional<SkillPackage> findByNameAndVersion(String name, String version);

  /** 全部生效版本。 */
  List<SkillPackage> listActive();

  /** 某 Skill 的版本历史（按导入时间倒序）。 */
  List<SkillPackage> listHistoryByName(String name);

  /** 是否已登记过该名 + 版本。 */
  boolean existsByNameAndVersion(String name, String version);

  /** 把该名指定版本置为 SUPERSEDED。 */
  void markSuperseded(String name, String previousVersion, Instant now);

  /** 把该名当前 ACTIVE 置为 REMOVED。 */
  void markRemoved(String name, Instant now);

  /**
   * 在同一事务内完成「旧版转 SUPERSEDED + 插入新版 ACTIVE」，返回落库后的新记录。
   *
   * <p>导入链路必须用本方法而不是分别调 {@link #markSuperseded} 与 {@link #save}：两步分开时若 {@code save} 失败， 库会停在没有
   * ACTIVE 的中间态，与磁盘上已切好的新版不一致。
   *
   * @param previousVersion 旧 ACTIVE 版本；无旧版传 {@code null}
   */
  SkillPackage replaceActive(
      String name, String previousVersion, SkillPackage newPackage, Instant now);
}
