package com.sableos.tool.filechange;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.filechange.FilePaths;
import com.sableos.core.filechange.PathBoundaryChecker;
import com.sableos.core.filechange.ReadVersionProbe;
import com.sableos.core.prompt.ReadStalenessChecker;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 044：生产核验器四态 + 边界校验收紧（权限被收回时按「无法确认」，不是「未变」）。 */
class SandboxFileReadStalenessCheckerTest {

  private static ReadStalenessChecker checkerWith(ReadVersionProbe probe) {
    return new SandboxFileReadStalenessChecker(probe);
  }

  private static ReadVersionProbe realProbe(PathBoundaryChecker boundary) {
    return new com.sableos.core.filechange.FileSystemReadVersionProbe(boundary);
  }

  @Test
  @DisplayName("未变：摘要一致 → UNCHANGED；篡改后 → CHANGED；删除后 → DELETED")
  void threeStates(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("calc.txt");
    Files.writeString(file, "return a + b\n");
    String recorded = FilePaths.sha256(file);
    ReadStalenessChecker checker = checkerWith(realProbe(null));
    String realPath = FilePaths.normalize(FilePaths.resolveRealPath(file));

    assertThat(ReadStalenessChecker.statusOf(recorded, checker.currentFile(realPath)))
        .isEqualTo(ReadStalenessChecker.Verification.UNCHANGED);

    // 同长度修改：长度不变、摘要变化
    Files.writeString(file, "return a - b\n");
    assertThat(ReadStalenessChecker.statusOf(recorded, checker.currentFile(realPath)))
        .isEqualTo(ReadStalenessChecker.Verification.CHANGED);

    Files.delete(file);
    assertThat(ReadStalenessChecker.statusOf(recorded, checker.currentFile(realPath)))
        .isEqualTo(ReadStalenessChecker.Verification.DELETED);
  }

  @Test
  @DisplayName("缺少版本记录：statusOf 直接 UNVERIFIABLE，不依赖任何磁盘版本")
  void missingVersionIsUnverifiable() {
    assertThat(ReadStalenessChecker.statusOf(null, ReadStalenessChecker.CurrentFile.present("abc")))
        .isEqualTo(ReadStalenessChecker.Verification.UNVERIFIABLE);
    assertThat(ReadStalenessChecker.statusOf("", ReadStalenessChecker.CurrentFile.present("abc")))
        .isEqualTo(ReadStalenessChecker.Verification.UNVERIFIABLE);
    assertThat(ReadStalenessChecker.statusOf("abc", null))
        .isEqualTo(ReadStalenessChecker.Verification.UNVERIFIABLE);
  }

  @Test
  @DisplayName("当前无权核验：边界校验抛异常 → 探针返回空 → UNVERIFIABLE（绝不当作未变）")
  void deniedBySandboxIsUnverifiable(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("secret.txt");
    Files.writeString(file, "secret");
    String recorded = FilePaths.sha256(file);
    PathBoundaryChecker denying =
        new PathBoundaryChecker() {
          @Override
          public void verifyRead(Path requestedPath, Path resolvedRealPath) {
            throw new SecurityException("沙箱拒绝");
          }

          @Override
          public void verifyWrite(Path requestedPath, Path resolvedRealPath) {
            throw new SecurityException("沙箱拒绝");
          }
        };
    ReadStalenessChecker checker = checkerWith(realProbe(denying));

    assertThat(
            ReadStalenessChecker.statusOf(recorded, checker.currentFile(FilePaths.normalize(file))))
        .isEqualTo(ReadStalenessChecker.Verification.UNVERIFIABLE);
  }

  @Test
  @DisplayName("目标不是普通文件 / 路径为空：探针返回无法核验")
  void nonRegularTargetIsUnverifiable(@TempDir Path dir) {
    ReadStalenessChecker checker = checkerWith(realProbe(null));

    assertThat(checker.currentFile(dir.toString()).comparable()).isFalse();
    assertThat(checker.currentFile("").comparable()).isFalse();
  }

  @Test
  @DisplayName("CurrentFile 工厂：deleted / present / unverifiable 语义不串")
  void currentFileFactories() {
    assertThat(ReadStalenessChecker.CurrentFile.deleted().exists()).isFalse();
    assertThat(ReadStalenessChecker.CurrentFile.deleted().sha256()).isNull();
    assertThat(ReadStalenessChecker.CurrentFile.present("abc").comparable()).isTrue();
    assertThat(ReadStalenessChecker.CurrentFile.present(null).comparable()).isFalse();
    assertThat(ReadStalenessChecker.CurrentFile.unverifiable().exists()).isTrue();
    assertThat(ReadStalenessChecker.CurrentFile.unverifiable().comparable()).isFalse();
  }

  @Test
  @DisplayName("比对只比内容三件套：路径记录不同但摘要一致 → UNCHANGED（软链重指向不算「无法确认」）")
  void comparisonIgnoresRecordedPathWhenContentMatches(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("same.txt");
    Files.writeString(file, "same content");
    String recorded = FilePaths.sha256(file);
    ReadStalenessChecker checker = checkerWith(realProbe(null));

    assertThat(ReadStalenessChecker.statusOf(recorded, checker.currentFile(file.toString())))
        .isEqualTo(ReadStalenessChecker.Verification.UNCHANGED);
  }
}
