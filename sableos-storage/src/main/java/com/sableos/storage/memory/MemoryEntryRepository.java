package com.sableos.storage.memory;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.ListCrudRepository;
import org.springframework.data.repository.query.Param;

/**
 * {@code memory_entries} 表的 Spring Data JPA 仓库。
 *
 * <p>查询方法严格区分 core / archival，确保截断只作用在归档区（契约二）。027 起补充结构化读取、关联键查重与授权作废。
 */
public interface MemoryEntryRepository extends ListCrudRepository<MemoryEntryEntity, Long> {

  @Query(
      "SELECT m FROM MemoryEntryEntity m WHERE m.profileName = :profileName AND m.scope = 'CORE' ORDER BY m.createdAt")
  List<MemoryEntryEntity> findCoreByProfile(@Param("profileName") String profileName);

  @Query(
      value =
          "SELECT * FROM memory_entries WHERE profile_name = :profileName AND scope = 'ARCHIVAL' ORDER BY created_at DESC LIMIT :limit",
      nativeQuery = true)
  List<MemoryEntryEntity> findRecentArchivalByProfile(
      @Param("profileName") String profileName, @Param("limit") int limit);

  @Query(
      value =
          "SELECT * FROM memory_entries WHERE profile_name = :profileName AND scope = 'ARCHIVAL' AND content LIKE :keyword ESCAPE '!' ORDER BY created_at DESC",
      nativeQuery = true)
  List<MemoryEntryEntity> searchArchivalByProfile(
      @Param("profileName") String profileName, @Param("keyword") String keyword);

  /** 027：结构化读取全部条目（含已作废），由服务层按分区 / 时效 / 作废过滤。 */
  @Query(
      "SELECT m FROM MemoryEntryEntity m WHERE m.profileName = :profileName ORDER BY m.createdAt")
  List<MemoryEntryEntity> findAllByProfile(@Param("profileName") String profileName);

  /** 027：对账探针——按 Agent + 分区 + 关联键定位真实写入证据。 */
  @Query(
      "SELECT m FROM MemoryEntryEntity m WHERE m.profileName = :profileName AND m.scope = :scope AND m.correlationId = :correlationId")
  Optional<MemoryEntryEntity> findByCorrelation(
      @Param("profileName") String profileName,
      @Param("scope") String scope,
      @Param("correlationId") String correlationId);

  /** 027：授权作废——仅影响本 Agent 且尚未作废的条目；影响 0 行即越界或不存在。 */
  @Modifying
  @Query(
      "UPDATE MemoryEntryEntity m SET m.invalidatedAt = :now, m.invalidatedBy = :actor "
          + "WHERE m.id = :id AND m.profileName = :profileName AND m.invalidatedAt IS NULL")
  int invalidateByIdAndProfile(
      @Param("id") Long id,
      @Param("profileName") String profileName,
      @Param("actor") String actor,
      @Param("now") java.time.Instant now);
}
