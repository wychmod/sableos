package com.sableos.persona;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 062 TC-062-02 / TC-062-03：自定义人格持久化、坏文件隔离与并发原子写。 */
class PersonaStoreTest {

  @TempDir Path root;

  @Test
  @DisplayName("创建、读取、更新、删除均落在规范目录")
  void crudPersistsAtCanonicalPath() throws IOException {
    PersonaStore store = store();

    Persona created = store.create(PersonaTestFixtures.draft("team-reviewer"));

    Path file = root.resolve("personas").resolve("team-reviewer").resolve("PERSONA.md");
    assertThat(created.source()).isEqualTo(PersonaSource.CUSTOM);
    assertThat(created.readonly()).isFalse();
    assertThat(file).isRegularFile();
    assertThat(PersonaTestFixtures.utf8(file)).contains("id: team-reviewer");

    PersonaDraft updated =
        new PersonaDraft(
            "team-reviewer",
            "团队审查员 v2",
            "engineering",
            "更新后的摘要",
            List.of("review", "v2"),
            2,
            List.of("read_file", "grep"),
            java.util.Map.of("max_iterations", 12),
            "# 更新后的正文");
    Persona saved = store.update("team-reviewer", updated);

    assertThat(saved.name()).isEqualTo("团队审查员 v2");
    assertThat(saved.tags()).containsExactly("review", "v2");
    assertThat(store.find("team-reviewer")).contains(saved);

    store.delete("team-reviewer");

    assertThat(root.resolve("personas").resolve("team-reviewer")).doesNotExist();
    assertThat(store.find("team-reviewer")).isEmpty();
  }

  @Test
  @DisplayName("新建 store 可从磁盘读回已有自定义人格，模拟进程重启")
  void newStoreReadsPersistedPersona() {
    store().create(PersonaTestFixtures.draft("persisted-persona"));

    PersonaStore restarted = store();

    assertThat(restarted.find("persisted-persona"))
        .get()
        .extracting(Persona::name)
        .isEqualTo("团队人格 persisted-persona");
  }

  @Test
  @DisplayName("坏文件与软链接条目只形成诊断，不阻断合法列表")
  void isolatesMalformedAndSymlinkEntries() throws IOException {
    PersonaStore store = store();
    store.create(PersonaTestFixtures.draft("good-persona"));

    Path broken = root.resolve("personas").resolve("broken-persona");
    Files.createDirectories(broken);
    Files.writeString(broken.resolve("PERSONA.md"), "---\nname: [broken\n---\n\n正文");

    Path outside = Files.createDirectories(root.resolve("outside"));
    Files.writeString(
        outside.resolve("PERSONA.md"), PersonaTestFixtures.markdown("linked-persona"));
    Path linked = root.resolve("personas").resolve("linked-persona");
    try {
      Files.createSymbolicLink(linked, outside);
    } catch (UnsupportedOperationException e) {
      Files.deleteIfExists(linked);
    }

    PersonaListing listing = store.list();

    assertThat(listing.items()).extracting(Persona::id).containsExactly("good-persona");
    assertThat(listing.diagnostics()).extracting(PersonaDiagnostic::id).contains("broken-persona");
    if (Files.isSymbolicLink(linked)) {
      assertThat(listing.diagnostics())
          .extracting(PersonaDiagnostic::code)
          .contains(PersonaErrorCode.SYMLINK_ESCAPE.name());
    }
  }

  @Test
  @DisplayName("重复创建返回稳定冲突码，失败不残留临时文件")
  void duplicateCreateConflictsWithoutResidue() throws IOException {
    PersonaStore store = store();
    store.create(PersonaTestFixtures.draft("duplicate-persona"));

    assertThatThrownBy(() -> store.create(PersonaTestFixtures.draft("duplicate-persona")))
        .isInstanceOf(PersonaException.class)
        .extracting(error -> ((PersonaException) error).code())
        .isEqualTo(PersonaErrorCode.PERSONA_ID_CONFLICT);

    try (Stream<Path> files = Files.walk(root.resolve("personas"))) {
      assertThat(files.map(path -> path.getFileName().toString()))
          .noneMatch(name -> name.startsWith(".PERSONA-"));
    }
  }

  @Test
  @DisplayName("并发更新同一 id 由分条锁串行化，最终文件仍可解析且无临时文件")
  void concurrentUpdatesKeepValidFinalFile() throws Exception {
    PersonaStore store = store();
    store.create(PersonaTestFixtures.draft("concurrent-persona"));

    ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    try {
      List<Future<?>> futures = new ArrayList<>();
      for (int index = 0; index < 24; index++) {
        int revision = index;
        futures.add(
            executor.submit(
                () ->
                    store.update(
                        "concurrent-persona",
                        new PersonaDraft(
                            "concurrent-persona",
                            "并发版本 " + revision,
                            "team",
                            "并发更新",
                            List.of("concurrent"),
                            revision + 1,
                            List.of("read_file"),
                            java.util.Map.of("max_iterations", 8),
                            "# 并发正文 " + revision))));
      }
      for (Future<?> future : futures) {
        try {
          future.get();
        } catch (ExecutionException error) {
          throw new AssertionError(error.getCause());
        }
      }
    } finally {
      executor.shutdownNow();
    }

    Persona finalPersona = store.find("concurrent-persona").orElseThrow();
    assertThat(finalPersona.version()).isBetween(1, 24);
    assertThat(finalPersona.body()).startsWith("# 并发正文 ");
    try (Stream<Path> files = Files.walk(root.resolve("personas"))) {
      assertThat(files.map(path -> path.getFileName().toString()))
          .noneMatch(name -> name.startsWith(".PERSONA-"));
    }
  }

  @Test
  @DisplayName("frontmatter.id 与目录名不一致时读取被拒绝")
  void rejectsMismatchedFrontmatterId() throws IOException {
    Path dir = root.resolve("personas").resolve("dir-name");
    Files.createDirectories(dir);
    Files.writeString(dir.resolve("PERSONA.md"), PersonaTestFixtures.markdown("other-name"));

    assertThatThrownBy(() -> store().find("dir-name"))
        .isInstanceOf(PersonaException.class)
        .extracting(error -> ((PersonaException) error).code())
        .isEqualTo(PersonaErrorCode.INVALID_PERSONA_DEFINITION);
  }

  @Test
  @DisplayName("非法 UTF-8 自定义文件进入诊断而不是拖垮列表")
  void invalidUtf8IsIsolated() throws IOException {
    Path dir = root.resolve("personas").resolve("invalid-utf8");
    Files.createDirectories(dir);
    Files.write(dir.resolve("PERSONA.md"), new byte[] {(byte) 0xC3, (byte) 0x28});

    PersonaListing listing = store().list();

    assertThat(listing.items()).isEmpty();
    assertThat(listing.diagnostics())
        .singleElement()
        .satisfies(
            diagnostic -> {
              assertThat(diagnostic.id()).isEqualTo("invalid-utf8");
              assertThat(diagnostic.code()).isEqualTo(PersonaErrorCode.INVALID_UTF8.name());
            });
  }

  @Test
  @DisplayName("递归 YAML 别名坏文件被诊断隔离，合法人格仍返回")
  void recursiveYamlIsIsolated() throws IOException {
    PersonaStore store = store();
    store.create(PersonaTestFixtures.draft("valid-persona"));
    Path dir = root.resolve("personas").resolve("bad-alias");
    Files.createDirectories(dir);
    Files.writeString(
        dir.resolve("PERSONA.md"),
        """
        ---
        id: bad-alias
        name: bad
        category: bad
        summary: bad
        recommended_settings: &a
          self: *a
        ---

        正文
        """);

    PersonaListing listing = store.list();

    assertThat(listing.items()).extracting(Persona::id).containsExactly("valid-persona");
    assertThat(listing.diagnostics())
        .singleElement()
        .satisfies(
            diagnostic -> {
              assertThat(diagnostic.id()).isEqualTo("bad-alias");
              assertThat(diagnostic.code())
                  .isEqualTo(PersonaErrorCode.INVALID_PERSONA_DEFINITION.name());
            });
  }

  @Test
  @DisplayName("单文件超过上限时读取被拒绝")
  void oversizedFileIsRejected() throws IOException {
    PersonaStore store =
        new PersonaStore(new PersonaBoundaryValidator(root.resolve("personas"), 64));
    Path dir = root.resolve("personas").resolve("too-large");
    Files.createDirectories(dir);
    Files.writeString(dir.resolve("PERSONA.md"), "x".repeat(65), StandardCharsets.UTF_8);

    assertThatThrownBy(() -> store.find("too-large"))
        .isInstanceOf(PersonaException.class)
        .extracting(error -> ((PersonaException) error).code())
        .isEqualTo(PersonaErrorCode.CONTENT_TOO_LARGE);
  }

  private PersonaStore store() {
    return new PersonaStore(
        new PersonaBoundaryValidator(
            root.resolve("personas"), PersonaMarkdownCodec.DEFAULT_MAX_FILE_BYTES));
  }
}
