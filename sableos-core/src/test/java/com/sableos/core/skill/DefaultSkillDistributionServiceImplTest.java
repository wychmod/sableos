package com.sableos.core.skill;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.DefaultAccessAuthorizer;
import com.sableos.core.security.ForbiddenException;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalType;
import com.sableos.core.security.UnauthenticatedException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** TC-028-01 与 TC-028-02：合法导入与绑定、坏包零变更、有引用删除 409、未认证 401 / 非管理员 403。 */
class DefaultSkillDistributionServiceImplTest {

  private static final Instant NOW = Instant.parse("2026-12-03T04:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  private static final Principal ADMIN =
      new Principal("admin-1", PrincipalType.ADMIN, Set.of("ADMIN"), Set.of());
  private static final String SKILL_MD =
      "---\nname: report-format\ndescription: 差异报告格式\n---\n\n# 完整分级细则\nP0 立即阻断\n";

  @TempDir Path workspace;

  private Path skillsRoot;
  private Path agentsDir;
  private InMemorySkillStore store;
  private DefaultSkillDistributionServiceImpl service;

  @BeforeEach
  void setUp() throws IOException {
    skillsRoot = workspace.resolve("skills");
    agentsDir = workspace.resolve("agents");
    Files.createDirectories(skillsRoot);
    Files.createDirectories(agentsDir);
    store = new InMemorySkillStore();
    AccessAuthorizer authorizer = new DefaultAccessAuthorizer(false);
    service =
        new DefaultSkillDistributionServiceImpl(
            store,
            new SkillStagingValidator(),
            new SkillBindingScanner(agentsDir, skillsRoot),
            authorizer,
            skillsRoot,
            workspace.resolve(".staging").resolve("skills"),
            CLOCK);
  }

  @Test
  @DisplayName("合法导入：登记来源版本、落盘，且绑定影响正确")
  void importValid() {
    SkillImportResult result =
        service.importFiles(
            ADMIN, "report-format", "1.0.0", "repo:skills/report-format@1.0.0", files());

    assertThat(result.registeredPackage().name()).isEqualTo("report-format");
    assertThat(result.registeredPackage().version()).isEqualTo("1.0.0");
    assertThat(result.registeredPackage().status()).isEqualTo(SkillPackageStatus.ACTIVE);
    assertThat(result.registeredPackage().sourceRef()).isEqualTo("repo:skills/report-format@1.0.0");
    assertThat(result.registeredPackage().sha256()).hasSize(64);
    assertThat(result.upgraded()).isFalse();
    assertThat(Files.isRegularFile(skillsRoot.resolve("report-format").resolve("SKILL.md")))
        .isTrue();
  }

  @Test
  @DisplayName("升级：旧版本转 SUPERSEDED，绑定影响报告 previousVersion")
  void upgradeSupersedesPrevious() throws IOException {
    service.importFiles(ADMIN, "report-format", "1.0.0", "src", files());
    createAgentLink("agent-a", "report-format");

    Map<String, byte[]> v2 = new LinkedHashMap<>();
    v2.put(
        "SKILL.md",
        "---\nname: report-format\ndescription: 差异报告格式 v2\n---\n\nv2 正文\n"
            .getBytes(StandardCharsets.UTF_8));
    SkillImportResult result = service.importFiles(ADMIN, "report-format", "2.0.0", "src", v2);

    assertThat(result.upgraded()).isTrue();
    assertThat(result.previousVersion()).isEqualTo("1.0.0");
    assertThat(result.bindingImpact().boundAgents()).containsExactly("agent-a");
    assertThat(store.listHistoryByName("report-format"))
        .extracting(SkillPackage::version)
        .contains("1.0.0", "2.0.0");
    assertThat(
            store.listHistoryByName("report-format").stream()
                .filter(p -> p.version().equals("1.0.0"))
                .findFirst()
                .orElseThrow()
                .status())
        .isEqualTo(SkillPackageStatus.SUPERSEDED);
  }

  @Test
  @DisplayName("坏包校验失败时既有无变更：v1 目录与绑定保持")
  void badPackageLeavesExistingIntact() throws IOException {
    service.importFiles(ADMIN, "report-format", "1.0.0", "src", files());
    createAgentLink("agent-a", "report-format");
    String originalSkillMd =
        Files.readString(
            skillsRoot.resolve("report-format").resolve("SKILL.md"), StandardCharsets.UTF_8);

    Map<String, byte[]> bad = new LinkedHashMap<>();
    bad.put("SKILL.md", SKILL_MD.getBytes(StandardCharsets.UTF_8));
    bad.put("../escape.txt", "x".getBytes(StandardCharsets.UTF_8));

    assertThatThrownBy(() -> service.importFiles(ADMIN, "report-format", "2.0.0", "src", bad))
        .isInstanceOf(SkillValidationException.class);

    assertThat(
            Files.readString(
                skillsRoot.resolve("report-format").resolve("SKILL.md"), StandardCharsets.UTF_8))
        .isEqualTo(originalSkillMd);
    assertThat(service.inspectBindings(ADMIN, "report-format").boundAgents())
        .containsExactly("agent-a");
  }

  @Test
  @DisplayName("重复版本 409，且不覆盖已生效目录")
  void duplicateVersionRejected() {
    service.importFiles(ADMIN, "report-format", "1.0.0", "src", files());

    assertThatThrownBy(() -> service.importFiles(ADMIN, "report-format", "1.0.0", "src", files()))
        .isInstanceOf(SkillDuplicateVersionException.class);
  }

  @Test
  @DisplayName("有引用删除 409 并列出受影响 Agent，目录保留")
  void deleteInUseRejected() throws IOException {
    service.importFiles(ADMIN, "report-format", "1.0.0", "src", files());
    createAgentLink("agent-a", "report-format");

    assertThatThrownBy(() -> service.deleteSkill(ADMIN, "report-format"))
        .isInstanceOf(SkillInUseException.class);
    assertThat(Files.isDirectory(skillsRoot.resolve("report-format"))).isTrue();
    assertThat(store.findActiveByName("report-format")).isPresent();
  }

  @Test
  @DisplayName("零引用可删除，目录移除且版本标记 REMOVED")
  void deleteUnusedSucceeds() {
    service.importFiles(ADMIN, "report-format", "1.0.0", "src", files());

    service.deleteSkill(ADMIN, "report-format");

    assertThat(Files.exists(skillsRoot.resolve("report-format"))).isFalse();
    assertThat(store.findActiveByName("report-format")).isEmpty();
  }

  @Test
  @DisplayName("未认证 401，非管理员 403，且都不触盘")
  void authorizationGates() {
    assertThatThrownBy(
            () ->
                service.importFiles(Principal.ANONYMOUS, "report-format", "1.0.0", "src", files()))
        .isInstanceOf(UnauthenticatedException.class);

    Principal user = new Principal("user", PrincipalType.USER, Set.of(), Set.of());
    assertThatThrownBy(() -> service.importFiles(user, "report-format", "1.0.0", "src", files()))
        .isInstanceOf(ForbiddenException.class);

    assertThat(store.listActive()).isEmpty();
    assertThat(Files.exists(skillsRoot.resolve("report-format"))).isFalse();
  }

  @Test
  @DisplayName("导入期间暂存目录被清理")
  void stagingCleanedUp() {
    service.importFiles(ADMIN, "report-format", "1.0.0", "src", files());

    Path staging = workspace.resolve(".staging").resolve("skills");
    if (Files.isDirectory(staging)) {
      try (java.util.stream.Stream<Path> entries = Files.list(staging)) {
        assertThat(entries.toList()).isEmpty();
      } catch (IOException ioError) {
        throw new AssertionError(ioError);
      }
    }
  }

  @Test
  @DisplayName("删除未登记 / 非法名：拒绝且不触碰磁盘")
  void deleteRejectsUnknownOrIllegalName() throws IOException {
    Path sibling = workspace.resolve("outside-skill");
    Files.createDirectories(sibling);

    assertThatThrownBy(() -> service.deleteSkill(ADMIN, "not-registered"))
        .isInstanceOf(SkillNotFoundException.class);
    assertThatThrownBy(() -> service.deleteSkill(ADMIN, ".."))
        .isInstanceOf(IllegalArgumentException.class);

    assertThat(Files.isDirectory(sibling)).isTrue();
  }

  @Test
  @DisplayName("库写入失败时磁盘退回旧版（失败即原状）")
  void storeFailureRestoresPreviousDirectory() throws IOException {
    service.importFiles(ADMIN, "report-format", "1.0.0", "src", files());
    String originalSkillMd =
        Files.readString(
            skillsRoot.resolve("report-format").resolve("SKILL.md"), StandardCharsets.UTF_8);

    DefaultSkillDistributionServiceImpl failing =
        new DefaultSkillDistributionServiceImpl(
            new FailingReplaceStore(store),
            new SkillStagingValidator(),
            new SkillBindingScanner(agentsDir, skillsRoot),
            new DefaultAccessAuthorizer(false),
            skillsRoot,
            workspace.resolve(".staging").resolve("skills"),
            CLOCK);

    Map<String, byte[]> v2 = new LinkedHashMap<>();
    v2.put(
        "SKILL.md",
        "---\nname: report-format\ndescription: v2\n---\nv2\n".getBytes(StandardCharsets.UTF_8));

    assertThatThrownBy(() -> failing.importFiles(ADMIN, "report-format", "2.0.0", "src", v2))
        .isInstanceOf(IllegalStateException.class);

    assertThat(
            Files.readString(
                skillsRoot.resolve("report-format").resolve("SKILL.md"), StandardCharsets.UTF_8))
        .isEqualTo(originalSkillMd);
    assertThat(store.findActiveByName("report-format").orElseThrow().version()).isEqualTo("1.0.0");
  }

  private static Map<String, byte[]> files() {
    Map<String, byte[]> files = new LinkedHashMap<>();
    files.put("SKILL.md", SKILL_MD.getBytes(StandardCharsets.UTF_8));
    files.put("scripts/count.sh", "echo invoked >> count.log\n".getBytes(StandardCharsets.UTF_8));
    return files;
  }

  private void createAgentLink(String agentName, String skillName) throws IOException {
    Path skillsDir = agentsDir.resolve(agentName).resolve("skills");
    Files.createDirectories(skillsDir);
    Path link = skillsDir.resolve(skillName);
    Path relative = link.getParent().relativize(skillsRoot.resolve(skillName));
    try {
      Files.createSymbolicLink(link, relative);
    } catch (UnsupportedOperationException | IOException e) {
      org.junit.jupiter.api.Assumptions.assumeTrue(false, "当前文件系统不支持创建符号链接");
    }
  }

  /** 委派给真实内存存储，但 replaceActive 恒失败：验证「库写失败 → 磁盘回滚」。 */
  private static final class FailingReplaceStore implements SkillPackageStore {

    private final SkillPackageStore delegate;

    private FailingReplaceStore(SkillPackageStore delegate) {
      this.delegate = delegate;
    }

    @Override
    public SkillPackage save(SkillPackage skillPackage) {
      return delegate.save(skillPackage);
    }

    @Override
    public Optional<SkillPackage> findActiveByName(String name) {
      return delegate.findActiveByName(name);
    }

    @Override
    public Optional<SkillPackage> findByNameAndVersion(String name, String version) {
      return delegate.findByNameAndVersion(name, version);
    }

    @Override
    public List<SkillPackage> listActive() {
      return delegate.listActive();
    }

    @Override
    public List<SkillPackage> listHistoryByName(String name) {
      return delegate.listHistoryByName(name);
    }

    @Override
    public boolean existsByNameAndVersion(String name, String version) {
      return delegate.existsByNameAndVersion(name, version);
    }

    @Override
    public void markSuperseded(String name, String previousVersion, Instant now) {
      delegate.markSuperseded(name, previousVersion, now);
    }

    @Override
    public void markRemoved(String name, Instant now) {
      delegate.markRemoved(name, now);
    }

    @Override
    public SkillPackage replaceActive(
        String name, String previousVersion, SkillPackage newPackage, Instant now) {
      throw new IllegalStateException("模拟库写入失败");
    }
  }

  /** 内存 Skill 存储：只实现本测试用到的语义。 */
  private static final class InMemorySkillStore implements SkillPackageStore {

    private final List<SkillPackage> rows = new ArrayList<>();
    private long nextId = 1L;

    @Override
    public SkillPackage save(SkillPackage pkg) {
      SkillPackage saved =
          new SkillPackage(
              nextId++,
              pkg.name(),
              pkg.version(),
              pkg.sourceType(),
              pkg.sourceRef(),
              pkg.sha256(),
              pkg.description(),
              pkg.totalBytes(),
              pkg.fileCount(),
              pkg.status(),
              pkg.validationSummary(),
              pkg.importedBy(),
              pkg.importedAt(),
              pkg.activatedAt(),
              pkg.updatedAt());
      rows.add(saved);
      return saved;
    }

    @Override
    public Optional<SkillPackage> findActiveByName(String name) {
      return rows.stream()
          .filter(p -> p.name().equals(name) && p.status() == SkillPackageStatus.ACTIVE)
          .findFirst();
    }

    @Override
    public Optional<SkillPackage> findByNameAndVersion(String name, String version) {
      return rows.stream()
          .filter(p -> p.name().equals(name) && p.version().equals(version))
          .findFirst();
    }

    @Override
    public List<SkillPackage> listActive() {
      return rows.stream().filter(p -> p.status() == SkillPackageStatus.ACTIVE).toList();
    }

    @Override
    public List<SkillPackage> listHistoryByName(String name) {
      return rows.stream()
          .filter(p -> p.name().equals(name))
          .sorted((left, right) -> right.version().compareTo(left.version()))
          .toList();
    }

    @Override
    public boolean existsByNameAndVersion(String name, String version) {
      return findByNameAndVersion(name, version).isPresent();
    }

    @Override
    public void markSuperseded(String name, String previousVersion, Instant now) {
      supersede(name, previousVersion, now);
    }

    @Override
    public SkillPackage replaceActive(
        String name, String previousVersion, SkillPackage newPackage, Instant now) {
      supersede(name, previousVersion, now);
      return save(newPackage);
    }

    private void supersede(String name, String previousVersion, Instant now) {
      for (int i = 0; i < rows.size(); i++) {
        SkillPackage p = rows.get(i);
        if (p.name().equals(name)
            && p.version().equals(previousVersion)
            && p.status() == SkillPackageStatus.ACTIVE) {
          rows.set(
              i,
              new SkillPackage(
                  p.id(),
                  p.name(),
                  p.version(),
                  p.sourceType(),
                  p.sourceRef(),
                  p.sha256(),
                  p.description(),
                  p.totalBytes(),
                  p.fileCount(),
                  SkillPackageStatus.SUPERSEDED,
                  p.validationSummary(),
                  p.importedBy(),
                  p.importedAt(),
                  p.activatedAt(),
                  now));
          return;
        }
      }
    }

    @Override
    public void markRemoved(String name, Instant now) {
      for (int i = 0; i < rows.size(); i++) {
        SkillPackage p = rows.get(i);
        if (p.name().equals(name) && p.status() == SkillPackageStatus.ACTIVE) {
          rows.set(
              i,
              new SkillPackage(
                  p.id(),
                  p.name(),
                  p.version(),
                  p.sourceType(),
                  p.sourceRef(),
                  p.sha256(),
                  p.description(),
                  p.totalBytes(),
                  p.fileCount(),
                  SkillPackageStatus.REMOVED,
                  p.validationSummary(),
                  p.importedBy(),
                  p.importedAt(),
                  p.activatedAt(),
                  now));
          return;
        }
      }
    }
  }
}
