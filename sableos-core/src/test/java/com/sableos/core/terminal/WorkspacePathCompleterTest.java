package com.sableos.core.terminal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 026：文件补全只返回工作区内且读白名单允许的真实文件。 */
class WorkspacePathCompleterTest {

  @TempDir Path workspace;

  @Test
  @DisplayName("只返回允许读取的文件，敏感文件、越界前缀与白名单拒绝项均不出现")
  void listsOnlyAllowedWorkspaceFiles() throws IOException {
    Files.createDirectories(workspace.resolve("docs"));
    Files.writeString(workspace.resolve("docs/a.md"), "a");
    Files.writeString(workspace.resolve("docs/b.md"), "b");
    Files.writeString(workspace.resolve("docs/secret.pem"), "secret");
    Files.writeString(workspace.resolve("blocked.txt"), "blocked");

    WorkspacePathCompleter completer =
        new WorkspacePathCompleter(
            workspace,
            path -> !path.getFileName().toString().equals("blocked.txt"),
            WorkspacePathCompleter.DEFAULT_MAX_DEPTH,
            WorkspacePathCompleter.DEFAULT_MAX_CANDIDATES);

    assertThat(completer.complete("docs/")).containsExactly("docs/a.md", "docs/b.md");
    assertThat(completer.complete("blocked")).isEmpty();
    assertThat(completer.complete("../")).isEmpty();
    assertThat(completer.complete("/etc")).isEmpty();
  }

  @Test
  @DisplayName("符号链接指向工作区外时不返回")
  void symlinkEscapeIsRejected() throws IOException {
    Path outside = Files.createTempFile("sableos-outside-", ".txt");
    outside.toFile().deleteOnExit();
    try {
      Files.createSymbolicLink(workspace.resolve("escape.txt"), outside);
    } catch (UnsupportedOperationException | IOException unsupported) {
      Assumptions.assumeTrue(false, "当前文件系统不支持符号链接");
    }
    WorkspacePathCompleter completer =
        new WorkspacePathCompleter(
            workspace,
            path -> true,
            WorkspacePathCompleter.DEFAULT_MAX_DEPTH,
            WorkspacePathCompleter.DEFAULT_MAX_CANDIDATES);

    assertThat(completer.complete("escape")).isEmpty();
  }

  @Test
  @DisplayName("scopedTo 只接受当前工作区内的子根")
  void scopedToRejectsOutsideDirectory() throws IOException {
    Path sub = Files.createDirectories(workspace.resolve("sub"));
    Files.writeString(sub.resolve("inside.txt"), "x");
    Path outside = Files.createTempDirectory("sableos-outside-");
    outside.toFile().deleteOnExit();
    WorkspacePathCompleter completer =
        new WorkspacePathCompleter(
            workspace,
            path -> true,
            WorkspacePathCompleter.DEFAULT_MAX_DEPTH,
            WorkspacePathCompleter.DEFAULT_MAX_CANDIDATES);

    assertThat(completer.scopedTo(sub).complete("")).containsExactly("inside.txt");
    assertThatThrownBy(() -> completer.scopedTo(outside))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
