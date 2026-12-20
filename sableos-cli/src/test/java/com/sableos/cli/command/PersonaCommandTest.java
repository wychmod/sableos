package com.sableos.cli.command;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 062 TC-062-05：轻命令四命令与 profile create --persona 的真实落盘行为。 */
class PersonaCommandTest {

  @TempDir Path workspace;

  private String previousRoot;

  @BeforeEach
  void setWorkspace() {
    previousRoot = System.getProperty(Workspace.ROOT_PROPERTY);
    System.setProperty(Workspace.ROOT_PROPERTY, workspace.toString());
  }

  @AfterEach
  void restoreWorkspace() {
    if (previousRoot == null) {
      System.clearProperty(Workspace.ROOT_PROPERTY);
    } else {
      System.setProperty(Workspace.ROOT_PROPERTY, previousRoot);
    }
  }

  @Test
  @DisplayName("persona list 默认输出全部 12 个内置预设")
  void listPrintsAllBuiltins() {
    PersonaCommand.ListCommand command = new PersonaCommand.ListCommand();

    String output = capture(command::run);

    assertThat(output).contains("code-reviewer", "software-engineer", "general-assistant");
    assertThat(output.lines().filter(line -> line.contains("BUILTIN"))).hasSize(12);
  }

  @Test
  @DisplayName("persona create/show/delete 与源文件、磁盘目录一致")
  void createShowDeleteRoundTrip() throws Exception {
    Path source = workspace.resolve("source-persona.md");
    Files.writeString(
        source,
        PersonaMarkdown("cli-persona", "CLI 人格", "team", "命令行创建的人格", "# CLI 正文"),
        StandardCharsets.UTF_8);

    PersonaCommand.CreateCommand create = new PersonaCommand.CreateCommand();
    create.id = "cli-persona";
    create.file = source;
    String createOutput = capture(create::run);

    Path personaFile = workspace.resolve("personas").resolve("cli-persona").resolve("PERSONA.md");
    assertThat(personaFile).isRegularFile();
    assertThat(createOutput).contains("已创建自定义人格", "cli-persona");

    PersonaCommand.ShowCommand show = new PersonaCommand.ShowCommand();
    show.id = "cli-persona";
    String showOutput = capture(show::run);
    assertThat(showOutput).contains("id: cli-persona", "source: CUSTOM", "# CLI 正文");

    PersonaCommand.DeleteCommand unconfirmed = new PersonaCommand.DeleteCommand();
    unconfirmed.id = "cli-persona";
    unconfirmed.confirmed = false;
    assertThat(capture(unconfirmed::run)).contains("--yes");
    assertThat(personaFile).isRegularFile();

    PersonaCommand.DeleteCommand confirmed = new PersonaCommand.DeleteCommand();
    confirmed.id = "cli-persona";
    confirmed.confirmed = true;
    assertThat(capture(confirmed::run)).contains("已删除自定义人格");
    assertThat(workspace.resolve("personas").resolve("cli-persona")).doesNotExist();
  }

  @Test
  @DisplayName("profile create --persona 生成独立 AGENT.md")
  void profileCreateFromPersonaCopiesIn() throws Exception {
    ProfileCommand.CreateCommand command = new ProfileCommand.CreateCommand();
    command.name = "cli-review-agent";
    command.persona = "code-reviewer";
    command.provider = "mock";
    command.model = "mock-model";

    String output = capture(command::run);

    Path agentFile = workspace.resolve("agents").resolve("cli-review-agent").resolve("AGENT.md");
    assertThat(agentFile).isRegularFile();
    String markdown = Files.readString(agentFile, StandardCharsets.UTF_8);
    assertThat(output).contains("已基于人格 code-reviewer 创建 Agent", "cli-review-agent");
    assertThat(markdown)
        .contains("name: cli-review-agent")
        .contains("provider:")
        .contains("model: mock-model")
        .contains("<!-- instantiated-from: BUILTIN:code-reviewer -->")
        .doesNotContain("persona_id");
  }

  @Test
  @DisplayName("profile create --persona 缺少 provider.model 时零写盘")
  void profileCreateRequiresExplicitProviderModel() {
    ProfileCommand.CreateCommand command = new ProfileCommand.CreateCommand();
    command.name = "cli-invalid-agent";
    command.persona = "general-assistant";
    command.provider = "mock";

    String output = capture(command::run);

    assertThat(output).isEmpty();
    assertThat(workspace.resolve("agents").resolve("cli-invalid-agent")).doesNotExist();
  }

  private static String capture(Runnable action) {
    PrintStream original = System.out;
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (PrintStream stream = new PrintStream(bytes, true, StandardCharsets.UTF_8)) {
      System.setOut(stream);
      action.run();
    } finally {
      System.setOut(original);
    }
    return bytes.toString(StandardCharsets.UTF_8);
  }

  private static String PersonaMarkdown(
      String id, String name, String category, String summary, String body) {
    return """
        ---
        id: %s
        name: %s
        category: %s
        summary: %s
        tags: [cli]
        version: 1
        recommended_tools: [read_file]
        recommended_settings:
          max_iterations: 8
        ---

        %s
        """
            .formatted(id, name, category, summary, body)
            .strip()
        + "\n";
  }
}
