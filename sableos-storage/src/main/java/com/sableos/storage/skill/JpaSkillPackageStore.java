package com.sableos.storage.skill;

import com.sableos.core.skill.SkillPackage;
import com.sableos.core.skill.SkillPackageStatus;
import com.sableos.core.skill.SkillPackageStore;
import com.sableos.core.skill.SkillSourceType;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link SkillPackageStore} 的 JPA 实现（028）。
 *
 * <p>写入不依赖内存锁：同一 name 的「先置旧版 SUPERSEDED、再插入新版 ACTIVE」由调用方的分段锁串行化， 库级 {@code
 * uq_skill_packages_single_active} 部分唯一索引做最终屏障，因此不存在在 {@code synchronized} 里做 JDBC 的问题。
 */
public class JpaSkillPackageStore implements SkillPackageStore {

  private static final String ACTIVE = SkillPackageStatus.ACTIVE.name();

  private final SkillPackageRepository repository;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：repository 是注入的 Spring Data 协作者，本类不暴露它也不返回其内部集合。"
              + "撤销条件：新增暴露该字段的 getter 或 public 字段。")
  public JpaSkillPackageStore(SkillPackageRepository repository) {
    this.repository = Objects.requireNonNull(repository, "repository 不能为空");
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public SkillPackage save(SkillPackage skillPackage) {
    Objects.requireNonNull(skillPackage, "skillPackage 不能为空");
    boolean isNew = skillPackage.id() <= 0L;
    SkillPackageEntity entity =
        isNew
            ? new SkillPackageEntity()
            : repository.findById(skillPackage.id()).orElseGet(SkillPackageEntity::new);
    apply(entity, skillPackage);
    return toRecord(repository.saveAndFlush(entity));
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<SkillPackage> findActiveByName(String name) {
    return repository.findFirstByNameAndStatus(name, ACTIVE).map(JpaSkillPackageStore::toRecord);
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<SkillPackage> findByNameAndVersion(String name, String version) {
    return repository.findFirstByNameAndVersion(name, version).map(JpaSkillPackageStore::toRecord);
  }

  @Override
  @Transactional(readOnly = true)
  public List<SkillPackage> listActive() {
    return repository.findByStatus(ACTIVE).stream().map(JpaSkillPackageStore::toRecord).toList();
  }

  @Override
  @Transactional(readOnly = true)
  public List<SkillPackage> listHistoryByName(String name) {
    return repository.findByNameOrderByImportedAtDesc(name).stream()
        .map(JpaSkillPackageStore::toRecord)
        .toList();
  }

  @Override
  @Transactional(readOnly = true)
  public boolean existsByNameAndVersion(String name, String version) {
    return repository.existsByNameAndVersion(name, version);
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public void markSuperseded(String name, String previousVersion, Instant now) {
    repository.markSuperseded(name, previousVersion, now);
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public void markRemoved(String name, Instant now) {
    repository.markRemoved(name, now);
  }

  /**
   * 单事务「旧版 SUPERSEDED + 新版 ACTIVE」。
   *
   * <p>顺序固定为先改旧行再插新行：反序会短暂出现两个 ACTIVE，撞上 {@code uq_skill_packages_single_active}。
   */
  @Override
  @Transactional(rollbackFor = Exception.class)
  public SkillPackage replaceActive(
      String name, String previousVersion, SkillPackage newPackage, Instant now) {
    Objects.requireNonNull(newPackage, "newPackage 不能为空");
    if (previousVersion != null && !previousVersion.isBlank()) {
      repository.markSuperseded(name, previousVersion, now);
    }
    SkillPackageEntity entity = new SkillPackageEntity();
    apply(entity, newPackage);
    return toRecord(repository.saveAndFlush(entity));
  }

  private static void apply(SkillPackageEntity entity, SkillPackage skillPackage) {
    entity.setName(skillPackage.name());
    entity.setVersion(skillPackage.version());
    entity.setSourceType(skillPackage.sourceType().name());
    entity.setSourceRef(skillPackage.sourceRef());
    entity.setSha256(skillPackage.sha256());
    entity.setDescription(skillPackage.description());
    entity.setTotalBytes(skillPackage.totalBytes());
    entity.setFileCount(skillPackage.fileCount());
    entity.setStatus(skillPackage.status().name());
    entity.setValidationSummary(skillPackage.validationSummary());
    entity.setImportedBy(skillPackage.importedBy());
    entity.setImportedAt(skillPackage.importedAt());
    entity.setActivatedAt(skillPackage.activatedAt());
    entity.setUpdatedAt(skillPackage.updatedAt());
  }

  private static SkillPackage toRecord(SkillPackageEntity entity) {
    return new SkillPackage(
        entity.getId() == null ? 0L : entity.getId(),
        entity.getName(),
        entity.getVersion(),
        SkillSourceType.valueOf(entity.getSourceType()),
        entity.getSourceRef(),
        entity.getSha256(),
        entity.getDescription(),
        entity.getTotalBytes(),
        entity.getFileCount(),
        SkillPackageStatus.valueOf(entity.getStatus()),
        entity.getValidationSummary(),
        entity.getImportedBy(),
        entity.getImportedAt(),
        entity.getActivatedAt(),
        entity.getUpdatedAt());
  }
}
