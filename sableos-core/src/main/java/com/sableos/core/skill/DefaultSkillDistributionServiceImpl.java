package com.sableos.core.skill;

import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.Principal;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Skill 分发编排的核心实现（028）。
 *
 * <p><b>六步流水线</b>：管理员鉴权 → 隔离暂存 → 静态校验 → 影响分析 → 分段锁内原子切换（含回滚）→ 落库登记。 任何失败都完整保留原生效版本与磁盘现状。
 *
 * <p><b>零脚本执行</b>：只做文件复制与文本解析，从不调用 {@code ProcessBuilder} / 脚本引擎。 <b>并发</b>：按 Skill 名分段的 {@link
 * ReentrantLock}，持锁期间可能有文件 IO 但不使用 {@code synchronized}（JDK 21 虚拟线程安全）。
 */
public class DefaultSkillDistributionServiceImpl implements SkillDistributionService {

  private static final Logger LOG =
      LoggerFactory.getLogger(DefaultSkillDistributionServiceImpl.class);

  private static final String SKILL_FILE = "SKILL.md";
  private static final int LOCK_STRIPES = 64;
  private static final String STAGING_DIR = ".staging";

  private final SkillPackageStore store;
  private final SkillStagingValidator validator;
  private final SkillBindingScanner bindingScanner;
  private final AccessAuthorizer authorizer;
  private final Path skillsRoot;
  private final Path stagingRoot;
  private final Clock clock;
  private final ReentrantLock[] stripes = new ReentrantLock[LOCK_STRIPES];

  public DefaultSkillDistributionServiceImpl(
      SkillPackageStore store,
      SkillStagingValidator validator,
      SkillBindingScanner bindingScanner,
      AccessAuthorizer authorizer,
      Path skillsRoot,
      Path stagingRoot,
      Clock clock) {
    this.store = Objects.requireNonNull(store, "store 不能为空");
    this.validator = Objects.requireNonNull(validator, "validator 不能为空");
    this.bindingScanner = Objects.requireNonNull(bindingScanner, "bindingScanner 不能为空");
    this.authorizer = Objects.requireNonNull(authorizer, "authorizer 不能为空");
    this.skillsRoot = Objects.requireNonNull(skillsRoot, "skillsRoot 不能为空");
    this.stagingRoot = Objects.requireNonNull(stagingRoot, "stagingRoot 不能为空");
    this.clock = clock == null ? Clock.systemUTC() : clock;
    for (int i = 0; i < LOCK_STRIPES; i++) {
      stripes[i] = new ReentrantLock();
    }
  }

  @Override
  public Principal requireAdmin(Principal actor) {
    return authorizer.requireAdmin(actor);
  }

  @Override
  public SkillImportResult importZip(
      Principal actor,
      String expectedName,
      String version,
      String sourceRef,
      InputStream zipStream) {
    authorizer.requireAdmin(actor);
    SkillStagingValidator.ValidatedSkill validated =
        validator.validateZip(expectedName, version, zipStream);
    return commit(actor, validated, version, sourceRef, SkillSourceType.ZIP_ARCHIVE);
  }

  @Override
  public SkillImportResult importFiles(
      Principal actor,
      String expectedName,
      String version,
      String sourceRef,
      Map<String, byte[]> files) {
    authorizer.requireAdmin(actor);
    SkillStagingValidator.ValidatedSkill validated =
        validator.validate(expectedName, version, files);
    return commit(actor, validated, version, sourceRef, SkillSourceType.DIRECTORY_SNAPSHOT);
  }

  @Override
  public List<SkillPackageDetail> listSkills(Principal actor) {
    authorizer.requireAdmin(actor);
    List<SkillPackageDetail> details = new ArrayList<>();
    for (SkillPackage active : store.listActive()) {
      details.add(
          new SkillPackageDetail(
              active,
              store.listHistoryByName(active.name()),
              bindingScanner.scan(active.name(), active.version())));
    }
    return List.copyOf(details);
  }

  @Override
  public Optional<SkillPackageDetail> getSkill(Principal actor, String name) {
    authorizer.requireAdmin(actor);
    Optional<SkillPackage> active = store.findActiveByName(name);
    if (active.isEmpty()) {
      return Optional.empty();
    }
    SkillPackage pkg = active.get();
    return Optional.of(
        new SkillPackageDetail(
            pkg, store.listHistoryByName(name), bindingScanner.scan(name, pkg.version())));
  }

  @Override
  public SkillBindingImpact inspectBindings(Principal actor, String name) {
    authorizer.requireAdmin(actor);
    String currentVersion = store.findActiveByName(name).map(SkillPackage::version).orElse(null);
    return bindingScanner.scan(name, currentVersion);
  }

  @Override
  public void deleteSkill(Principal actor, String name) {
    authorizer.requireAdmin(actor);
    if (name == null || !SkillStagingValidator.NAME_PATTERN.matcher(name).matches()) {
      throw new IllegalArgumentException("Skill 名格式非法");
    }
    ReentrantLock lock = lockFor(name);
    lock.lock();
    try {
      Optional<SkillPackage> active = store.findActiveByName(name);
      if (active.isEmpty()) {
        throw new SkillNotFoundException(name);
      }
      SkillBindingImpact impact =
          bindingScanner.scan(name, active.map(SkillPackage::version).orElse(null));
      if (!impact.boundAgents().isEmpty()) {
        throw new SkillInUseException(name, impact.boundAgents());
      }
      deleteRecursively(skillsRoot.resolve(name));
      store.markRemoved(name, clock.instant());
      LOG.info("Skill 已移除：name={}", safe(name));
    } finally {
      lock.unlock();
    }
  }

  // ---------------------------------------------------------------- 提交与原子切换

  private SkillImportResult commit(
      Principal actor,
      SkillStagingValidator.ValidatedSkill validated,
      String version,
      String sourceRef,
      SkillSourceType sourceType) {
    String name = validated.skillName();
    ReentrantLock lock = lockFor(name);
    lock.lock();
    try {
      if (store.existsByNameAndVersion(name, version)) {
        throw new SkillDuplicateVersionException(name, version);
      }
      Optional<SkillPackage> previousActive = store.findActiveByName(name);
      String previousVersion = previousActive.map(SkillPackage::version).orElse(null);
      Path target = skillsRoot.resolve(name);
      Path staging = createStagingDir(validated.files());
      Path backup = null;
      try {
        if (Files.isDirectory(target)) {
          backup = stagingRoot.resolve("backup-" + clock.millis() + "-" + name);
          moveDirectory(target, backup);
        }
        moveDirectory(staging, target);
      } catch (RuntimeException moveFailure) {
        restoreBackup(target, backup);
        deleteRecursively(staging);
        throw moveFailure;
      }
      deleteRecursively(staging);

      Instant now = clock.instant();
      SkillPackage registered;
      try {
        // 单事务「旧版 SUPERSEDED + 新版 ACTIVE」：失败时库与磁盘都不留中间态。
        registered =
            store.replaceActive(
                name,
                previousVersion,
                new SkillPackage(
                    0L,
                    name,
                    version,
                    sourceType,
                    sourceRef == null ? "" : sourceRef,
                    validated.report().sha256(),
                    validated.description(),
                    validated.report().totalBytes(),
                    validated.report().fileCount(),
                    SkillPackageStatus.ACTIVE,
                    summarize(validated.report()),
                    actor == null ? "" : actor.id(),
                    now,
                    now,
                    now),
                now);
      } catch (RuntimeException saveFailure) {
        // 库没写成：把磁盘退回旧版，保证「失败即原状」。
        restoreBackup(target, backup);
        throw saveFailure;
      }
      deleteRecursively(backup);
      SkillBindingImpact impact = bindingScanner.scan(name, version);
      LOG.info(
          "Skill 导入成功：name={} version={} upgraded={} boundAgents={}",
          safe(name),
          safe(version),
          previousVersion != null,
          impact.boundAgents().size());
      return new SkillImportResult(
          registered, validated.report(), impact, previousVersion != null, previousVersion);
    } finally {
      lock.unlock();
    }
  }

  private Path createStagingDir(Map<String, byte[]> files) {
    Path dir;
    try {
      Files.createDirectories(stagingRoot);
      dir = Files.createTempDirectory(stagingRoot, "skill-");
      for (Map.Entry<String, byte[]> entry : files.entrySet()) {
        Path target = dir.resolve(entry.getKey()).normalize();
        if (!target.startsWith(dir)) {
          throw new SkillValidationException(
              "Skill 包校验失败 [PATH_TRAVERSAL]: 检测到越界路径",
              new SkillValidationReport(false, null, null, "", 0, 0, List.of(), List.of()));
        }
        Path parent = target.getParent();
        if (parent != null) {
          Files.createDirectories(parent);
        }
        Files.write(target, entry.getValue());
      }
      return dir;
    } catch (IOException e) {
      throw new UncheckedIOException("Skill 暂存写入失败", e);
    }
  }

  private static void moveDirectory(Path from, Path to) {
    try {
      Path parent = to.getParent();
      if (parent != null) {
        Files.createDirectories(parent);
      }
      try {
        Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
      } catch (java.nio.file.AtomicMoveNotSupportedException notAtomic) {
        Files.move(from, to);
      }
    } catch (IOException e) {
      throw new UncheckedIOException("Skill 目录切换失败", e);
    }
  }

  private static void restoreBackup(Path target, Path backup) {
    if (backup == null) {
      return;
    }
    try {
      deleteRecursively(target);
      if (Files.exists(backup)) {
        moveDirectory(backup, target);
      }
    } catch (RuntimeException restoreFailure) {
      LOG.error("Skill 回滚失败（需人工核对）：target={}", safe(String.valueOf(target)));
    }
  }

  private static void deleteRecursively(Path path) {
    if (path == null || !Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
      return;
    }
    try (Stream<Path> walk = Files.walk(path)) {
      for (Path entry : walk.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(entry);
      }
    } catch (IOException e) {
      LOG.warn("清理目录失败：{}", safe(String.valueOf(path)));
    }
  }

  private static String summarize(SkillValidationReport report) {
    if (report.scriptPaths().isEmpty()) {
      return "valid=true scripts=0 files=" + report.fileCount();
    }
    return "valid=true scripts="
        + report.scriptPaths().size()
        + " "
        + String.join(",", report.scriptPaths());
  }

  private ReentrantLock lockFor(String name) {
    return stripes[Math.floorMod(name.hashCode(), LOCK_STRIPES)];
  }

  private static String safe(String value) {
    return value == null ? "" : value.replaceAll("[\r\n]", "_");
  }
}
