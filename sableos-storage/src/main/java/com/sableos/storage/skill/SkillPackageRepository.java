package com.sableos.storage.skill;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * {@code skill_packages} 表的 Spring Data JPA 仓库（028）。
 *
 * <p>状态迁移一律是条件 {@code UPDATE}：{@code WHERE status = 'ACTIVE'} 保证并发下只有真正生效的行被改写， 是「同一 name 至多一个
 * ACTIVE」的代码侧屏障，库级部分唯一索引兜底。
 */
public interface SkillPackageRepository extends JpaRepository<SkillPackageEntity, Long> {

  Optional<SkillPackageEntity> findFirstByNameAndStatus(String name, String status);

  Optional<SkillPackageEntity> findFirstByNameAndVersion(String name, String version);

  boolean existsByNameAndVersion(String name, String version);

  List<SkillPackageEntity> findByStatus(String status);

  List<SkillPackageEntity> findByStatusOrderByImportedAtDesc(String status);

  List<SkillPackageEntity> findByNameOrderByImportedAtDesc(String name);

  @Modifying
  @Query(
      "UPDATE SkillPackageEntity p SET p.status = 'SUPERSEDED', p.updatedAt = :now "
          + "WHERE p.name = :name AND p.version = :version AND p.status = 'ACTIVE'")
  int markSuperseded(
      @Param("name") String name, @Param("version") String version, @Param("now") Instant now);

  @Modifying
  @Query(
      "UPDATE SkillPackageEntity p SET p.status = 'REMOVED', p.updatedAt = :now "
          + "WHERE p.name = :name AND p.status = 'ACTIVE'")
  int markRemoved(@Param("name") String name, @Param("now") Instant now);
}
