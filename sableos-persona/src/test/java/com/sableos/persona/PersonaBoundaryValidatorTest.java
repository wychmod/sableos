package com.sableos.persona;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 062 TC-062-03：id、路径、软链接与大小边界。 */
class PersonaBoundaryValidatorTest {

  @TempDir Path root;

  @ParameterizedTest
  @ValueSource(
      strings = {
        "../escape",
        "../../etc/passwd",
        "/etc/passwd",
        "C:\\Windows\\system.ini",
        "UPPER",
        "a",
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
        "team_reviewer",
        "team reviewer"
      })
  @DisplayName("非法 id 在触碰文件系统前被拒绝")
  void rejectsIllegalIds(String id) {
    PersonaBoundaryValidator validator = validator(1024);

    assertThatThrownBy(() -> validator.personaFile(id))
        .isInstanceOf(PersonaException.class)
        .extracting(error -> ((PersonaException) error).code())
        .isEqualTo(PersonaErrorCode.INVALID_PERSONA_ID);
  }

  @Test
  @DisplayName("合法 id 解析到人格根下的固定文件")
  void resolvesInsidePersonasRoot() {
    PersonaBoundaryValidator validator = validator(1024);

    assertThat(validator.personaFile("team-reviewer"))
        .isEqualTo(root.resolve("personas").resolve("team-reviewer").resolve("PERSONA.md"));
  }

  @Test
  @DisplayName("人格根目录或条目为符号链接时拒绝读取")
  void rejectsSymlinkRootDirectoryAndFile() throws IOException {
    Path outside = Files.createDirectories(root.resolve("outside"));
    Files.writeString(
        outside.resolve("PERSONA.md"), PersonaTestFixtures.markdown("outside-persona"));

    Path personas = root.resolve("personas");
    Files.createSymbolicLink(personas, outside);
    assertRejected(
        () -> validator(1024).verifyReadPath("outside-persona"), PersonaErrorCode.SYMLINK_ESCAPE);
    Files.delete(personas);

    Files.createDirectories(personas);
    Files.createSymbolicLink(personas.resolve("linked-persona"), outside);
    assertRejected(
        () -> validator(1024).verifyReadPath("linked-persona"), PersonaErrorCode.SYMLINK_ESCAPE);
    Files.delete(personas.resolve("linked-persona"));

    Files.createDirectories(personas.resolve("file-persona"));
    Files.createSymbolicLink(
        personas.resolve("file-persona").resolve("PERSONA.md"), outside.resolve("PERSONA.md"));
    assertRejected(
        () -> validator(1024).verifyReadPath("file-persona"), PersonaErrorCode.SYMLINK_ESCAPE);
  }

  @Test
  @DisplayName("读取时执行单文件大小上限")
  void rejectsOversizedFile() throws IOException {
    PersonaBoundaryValidator validator = validator(64);
    Path file = root.resolve("oversized").resolve("PERSONA.md");
    Files.createDirectories(file.getParent());
    Files.writeString(file, "x".repeat(65), StandardCharsets.UTF_8);

    assertRejected(() -> validator.readBytes(file), PersonaErrorCode.CONTENT_TOO_LARGE);
  }

  @Test
  @DisplayName("写入路径拒绝已被非目录文件占用的条目")
  void rejectsRegularFileOccupyingPersonaDirectory() throws IOException {
    PersonaBoundaryValidator validator = validator(1024);
    Files.createDirectories(root.resolve("personas"));
    Files.writeString(root.resolve("personas").resolve("occupied"), "not-a-directory");

    assertRejected(
        () -> validator.verifyWritePath("occupied"), PersonaErrorCode.PATH_OUTSIDE_BOUNDARY);
  }

  private PersonaBoundaryValidator validator(int maxBytes) {
    return new PersonaBoundaryValidator(root.resolve("personas"), maxBytes);
  }

  private static void assertRejected(Runnable action, PersonaErrorCode expected) {
    try {
      action.run();
    } catch (PersonaException error) {
      assertThat(error.code()).isEqualTo(expected);
      return;
    } catch (UnsupportedOperationException error) {
      Assumptions.abort("当前文件系统不支持符号链接：" + error.getMessage());
    }
    throw new AssertionError("预期抛出 PersonaException(" + expected + ")");
  }
}
