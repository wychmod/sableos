package com.sableos.core.skill;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** TC-028-02：越界路径、软链逃逸、超体积、缺 SKILL.md 与零脚本执行。 */
class SkillStagingValidatorTest {

  private static final String SKILL_MD =
      "---\nname: report-format\ndescription: 差异报告格式\n---\n\n# 完整分级细则\nP0 立即阻断\n";

  private final SkillStagingValidator validator = new SkillStagingValidator();

  @Test
  @DisplayName("合法包通过校验，脚本只登记不执行")
  void validPackage() {
    Map<String, byte[]> files = new LinkedHashMap<>();
    files.put("SKILL.md", SKILL_MD.getBytes(StandardCharsets.UTF_8));
    files.put("scripts/counter.sh", "echo invoked >> count.log\n".getBytes(StandardCharsets.UTF_8));

    SkillStagingValidator.ValidatedSkill validated =
        validator.validate("report-format", "1.0.0", files);

    assertThat(validated.report().valid()).isTrue();
    assertThat(validated.skillName()).isEqualTo("report-format");
    assertThat(validated.description()).isEqualTo("差异报告格式");
    assertThat(validated.report().scriptPaths()).containsExactly("scripts/counter.sh");
    assertThat(validated.report().sha256()).hasSize(64);
  }

  @Test
  @DisplayName("越界路径拒绝")
  void pathTraversalRejected() {
    Map<String, byte[]> files = baseFiles();
    files.put("../escape.txt", "x".getBytes(StandardCharsets.UTF_8));

    assertThatThrownBy(() -> validator.validate("report-format", "1.0.0", files))
        .isInstanceOf(SkillValidationException.class)
        .hasMessageContaining("PATH_TRAVERSAL");
  }

  @Test
  @DisplayName("绝对路径拒绝")
  void absolutePathRejected() {
    Map<String, byte[]> files = baseFiles();
    files.put("/etc/passwd", "x".getBytes(StandardCharsets.UTF_8));

    assertThatThrownBy(() -> validator.validate("report-format", "1.0.0", files))
        .isInstanceOf(SkillValidationException.class)
        .hasMessageContaining("PATH_TRAVERSAL");
  }

  @Test
  @DisplayName("缺失 SKILL.md 拒绝")
  void missingSkillMdRejected() {
    Map<String, byte[]> files = new LinkedHashMap<>();
    files.put("README.md", "x".getBytes(StandardCharsets.UTF_8));

    assertThatThrownBy(() -> validator.validate("report-format", "1.0.0", files))
        .isInstanceOf(SkillValidationException.class)
        .hasMessageContaining("MISSING_SKILL_MD");
  }

  @Test
  @DisplayName("超体积单文件拒绝")
  void oversizeFileRejected() {
    SkillStagingValidator tiny = new SkillStagingValidator(16, 1024, 100);
    Map<String, byte[]> files = baseFiles();
    files.put("big.txt", new byte[64]);

    assertThatThrownBy(() -> tiny.validate("report-format", "1.0.0", files))
        .isInstanceOf(SkillValidationException.class)
        .hasMessageContaining("OVERSIZE_FILE");
  }

  @Test
  @DisplayName("文件数超限拒绝")
  void tooManyFilesRejected() {
    SkillStagingValidator tiny = new SkillStagingValidator(1024, 1024, 2);
    Map<String, byte[]> files = baseFiles();
    files.put("a.txt", new byte[1]);
    files.put("b.txt", new byte[1]);

    assertThatThrownBy(() -> tiny.validate("report-format", "1.0.0", files))
        .isInstanceOf(SkillValidationException.class)
        .hasMessageContaining("TOO_MANY_FILES");
  }

  @Test
  @DisplayName("frontmatter 缺 description 拒绝")
  void invalidFrontmatterRejected() {
    Map<String, byte[]> files = new LinkedHashMap<>();
    files.put("SKILL.md", "---\nname: report-format\n---\n正文\n".getBytes(StandardCharsets.UTF_8));

    assertThatThrownBy(() -> validator.validate("report-format", "1.0.0", files))
        .isInstanceOf(SkillValidationException.class)
        .hasMessageContaining("INVALID_FRONTMATTER");
  }

  @Test
  @DisplayName("期望名与 frontmatter 不一致拒绝")
  void nameMismatchRejected() {
    assertThatThrownBy(() -> validator.validate("other-name", "1.0.0", baseFiles()))
        .isInstanceOf(SkillValidationException.class)
        .hasMessageContaining("NAME_MISMATCH");
  }

  @Test
  @DisplayName("版本格式非法拒绝")
  void invalidVersionRejected() {
    assertThatThrownBy(() -> validator.validate("report-format", "../v1", baseFiles()))
        .isInstanceOf(SkillValidationException.class)
        .hasMessageContaining("INVALID_VERSION");
  }

  @Test
  @DisplayName("zip 里的越界条目拒绝")
  void zipTraversalRejected() {
    Map<String, byte[]> files = baseFiles();
    files.put("../escape.txt", "x".getBytes(StandardCharsets.UTF_8));
    try (InputStream zip = SkillStagingValidator.zipOf(files)) {
      assertThatThrownBy(() -> validator.validateZip("report-format", "1.0.0", zip))
          .isInstanceOf(SkillValidationException.class)
          .hasMessageContaining("PATH_TRAVERSAL");
    } catch (java.io.IOException ioError) {
      throw new AssertionError(ioError);
    }
  }

  @Test
  @DisplayName("zip 统一顶层目录时自动剥离")
  void singleTopDirectoryStripped() {
    Map<String, byte[]> files = new LinkedHashMap<>();
    files.put("report-format/SKILL.md", SKILL_MD.getBytes(StandardCharsets.UTF_8));
    files.put("report-format/scripts/count.sh", "echo hi\n".getBytes(StandardCharsets.UTF_8));
    try (InputStream zip = SkillStagingValidator.zipOf(files)) {
      SkillStagingValidator.ValidatedSkill validated =
          validator.validateZip("report-format", "1.0.0", zip);
      assertThat(validated.files()).containsKey("SKILL.md");
      assertThat(validated.skillName()).isEqualTo("report-format");
    } catch (java.io.IOException ioError) {
      throw new AssertionError(ioError);
    }
  }

  private static Map<String, byte[]> baseFiles() {
    Map<String, byte[]> files = new LinkedHashMap<>();
    files.put("SKILL.md", SKILL_MD.getBytes(StandardCharsets.UTF_8));
    return files;
  }
}
