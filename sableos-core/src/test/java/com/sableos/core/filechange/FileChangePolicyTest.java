package com.sableos.core.filechange;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 025 / TC-025-02、FR-003：版本校验模式决策矩阵、不受保护前缀判定与审批工具清单。 */
class FileChangePolicyTest {

  private static final long MAX_SNAPSHOT_BYTES = 1_048_576L;
  private static final int MAX_DIFF_PREVIEW_BYTES = 8192;
  private static final int MAX_TRACKED_VERSIONS = 64;

  @TempDir Path tempDir;

  private Path baseDir;

  @BeforeEach
  void setUp() throws IOException {
    baseDir = tempDir.toRealPath();
    Files.createDirectories(baseDir.resolve("generated"));
    Files.createDirectories(baseDir.resolve("shared"));
  }

  private FileChangePolicy policy(
      List<String> unattended, List<String> versionChecked, List<String> unprotected) {
    return new FileChangePolicy(
        true,
        true,
        unattended,
        versionChecked,
        unprotected,
        baseDir,
        MAX_SNAPSHOT_BYTES,
        OversizedSnapshotBehavior.REJECT_WRITE,
        MAX_DIFF_PREVIEW_BYTES,
        MAX_TRACKED_VERSIONS);
  }

  @Test
  @DisplayName("TC-025-02：目标不存在一律 MUST_NOT_EXIST（与是否交互、是否命中 glob 无关）")
  void missingTargetAlwaysRequiresAbsence() {
    FileChangePolicy policy =
        policy(List.of("**/generated/**"), List.of("**/generated/**"), List.of());

    assertThat(policy.resolveMode(baseDir.resolve("new.txt"), false, true))
        .isEqualTo(VersionCheckMode.MUST_NOT_EXIST);
    assertThat(policy.resolveMode(baseDir.resolve("generated/new.txt"), false, false))
        .isEqualTo(VersionCheckMode.MUST_NOT_EXIST);
  }

  @Test
  @DisplayName("TC-025-02：显式纳入版本检查的生成路径优先于无人值守覆盖（绝对与相对 glob 都生效）")
  void versionCheckedGeneratedPathWinsOverUnattendedOverwrite() {
    Path generated = baseDir.resolve("generated/report.md");
    FileChangePolicy absolute =
        policy(List.of("**/generated/**"), List.of("**/generated/**"), List.of());
    FileChangePolicy relative = policy(List.of("generated/**"), List.of("generated/**"), List.of());

    assertThat(absolute.resolveMode(generated, true, false))
        .isEqualTo(VersionCheckMode.REQUIRE_VERSION_MATCH);
    assertThat(relative.resolveMode(generated, true, false))
        .isEqualTo(VersionCheckMode.REQUIRE_VERSION_MATCH);
    assertThat(absolute.resolveMode(baseDir.resolve("other.md"), true, false))
        .isEqualTo(VersionCheckMode.UNATTENDED_OVERWRITE);
  }

  @Test
  @DisplayName("TC-025-02：无人值守覆盖路径保留既有报表覆盖约定，不要求先读")
  void unattendedOverwriteKeepsLegacyContract() {
    FileChangePolicy policy = policy(List.of("**/reports/**"), List.of(), List.of());

    assertThat(policy.resolveMode(baseDir.resolve("reports/daily.md"), true, true))
        .isEqualTo(VersionCheckMode.UNATTENDED_OVERWRITE);
  }

  @Test
  @DisplayName("TC-025-01：交互入口默认先读后写；无人值守入口直接覆盖")
  void interactiveRequiresReadOnlyForInteractiveEntrypoints() {
    FileChangePolicy policy = policy(List.of(), List.of(), List.of());
    Path target = baseDir.resolve("a.txt");

    assertThat(policy.resolveMode(target, true, true))
        .isEqualTo(VersionCheckMode.REQUIRE_VERSION_MATCH);
    assertThat(policy.resolveMode(target, true, false))
        .isEqualTo(VersionCheckMode.UNATTENDED_OVERWRITE);
  }

  @Test
  @DisplayName("TC-025-05：不受保护前缀只命中自身与子路径，不误伤同名前缀的兄弟目录")
  void unprotectedPrefixMatchesOnlyItselfAndDescendants() {
    FileChangePolicy policy =
        policy(List.of(), List.of(), List.of(baseDir.resolve("shared").toString()));

    assertThat(policy.isUnprotectedPath(baseDir.resolve("shared"))).isTrue();
    assertThat(policy.isUnprotectedPath(baseDir.resolve("shared/deep/file.txt"))).isTrue();
    assertThat(policy.isUnprotectedPath(baseDir.resolve("shared-other"))).isFalse();
    assertThat(policy.isUnprotectedPath(baseDir.resolve("other"))).isFalse();
    assertThat(policy(List.of(), List.of(), List.of()).isUnprotectedPath(baseDir.resolve("shared")))
        .isFalse();
  }

  @Test
  @DisplayName("受保护提交总开关与既有目标体积上限（提交器与审批解析器共用）")
  void protectionSwitchAndTargetSizeCap() {
    FileChangePolicy enabled = policy(List.of(), List.of(), List.of());
    FileChangePolicy disabled =
        new FileChangePolicy(
            false,
            true,
            List.of(),
            List.of(),
            List.of(),
            baseDir,
            MAX_SNAPSHOT_BYTES,
            OversizedSnapshotBehavior.REJECT_WRITE,
            MAX_DIFF_PREVIEW_BYTES,
            MAX_TRACKED_VERSIONS);

    assertThat(enabled.protectionEnabled()).isTrue();
    assertThat(disabled.protectionEnabled()).isFalse();
    assertThat(FileChangePolicy.isTargetSizeAllowed(FileChangePolicy.maxTargetBytes())).isTrue();
    assertThat(FileChangePolicy.isTargetSizeAllowed(FileChangePolicy.maxTargetBytes() + 1))
        .isFalse();
    assertThat(FileChangePolicy.isTargetSizeAllowed(-1L)).isTrue();
  }

  @Test
  @DisplayName("空 / null 配置不抛异常：glob 与前缀都退化为空集合，上限按构造值生效")
  void nullConfigurationIsSafe() {
    FileChangePolicy policy =
        new FileChangePolicy(
            true,
            false,
            null,
            null,
            null,
            null,
            MAX_SNAPSHOT_BYTES,
            null,
            MAX_DIFF_PREVIEW_BYTES,
            MAX_TRACKED_VERSIONS);

    assertThat(policy.resolveMode(baseDir.resolve("a.txt"), true, true))
        .isEqualTo(VersionCheckMode.UNATTENDED_OVERWRITE);
    assertThat(policy.isUnprotectedPath(baseDir)).isFalse();
    assertThat(policy.maxSnapshotBytes()).isEqualTo(MAX_SNAPSHOT_BYTES);
    assertThat(policy.oversizedSnapshotBehavior())
        .isEqualTo(OversizedSnapshotBehavior.SKIP_SNAPSHOT_NON_ROLLBACKABLE);
  }
}
