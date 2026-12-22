package com.sableos.cli.command;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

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

    String output = capture(command::call);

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
    String createOutput = capture(create::call);

    Path personaFile = workspace.resolve("personas").resolve("cli-persona").resolve("PERSONA.md");
    assertThat(personaFile).isRegularFile();
    assertThat(createOutput).contains("已创建自定义人格", "cli-persona");

    PersonaCommand.ShowCommand show = new PersonaCommand.ShowCommand();
    show.id = "cli-persona";
    String showOutput = capture(show::call);
    assertThat(showOutput).contains("id: cli-persona", "source: CUSTOM", "# CLI 正文");

    PersonaCommand.DeleteCommand unconfirmed = new PersonaCommand.DeleteCommand();
    unconfirmed.id = "cli-persona";
    unconfirmed.confirmed = false;
    assertThat(capture(unconfirmed::call)).contains("--yes");
    assertThat(personaFile).isRegularFile();

    PersonaCommand.DeleteCommand confirmed = new PersonaCommand.DeleteCommand();
    confirmed.id = "cli-persona";
    confirmed.confirmed = true;
    assertThat(capture(confirmed::call)).contains("已删除自定义人格");
    assertThat(workspace.resolve("personas").resolve("cli-persona")).doesNotExist();
  }

  @Test
  @DisplayName("profile create --persona 生成独立 AGENT.md")
  void profileCreateFromPersonaCopiesIn() throws Exception {
    writeProviderConfig(
        """
        sableos:
          providers:
            - name: mock
              type: mock
              default-model: mock-model
        """);
    ProfileCommand.CreateCommand command = new ProfileCommand.CreateCommand();
    command.name = "cli-review-agent";
    command.persona = "code-reviewer";
    command.provider = "mock";
    command.model = "mock-model";

    String output = capture(command::call);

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
  @DisplayName("profile create --persona 省略 --model 时解析 provider 默认模型并退出 0")
  void profileCreateUsesConfiguredDefaultModelWithoutWritingModelFlag() throws Exception {
    writeProviderConfig(
        """
        sableos:
          providers:
            - name: mock
              type: mock
              default-model: mock-model
        """);

    CliResult result =
        execute(
            "profile",
            "create",
            "cli-default-agent",
            "--persona",
            "general-assistant",
            "--provider",
            "mock");

    assertThat(result.exitCode()).isZero();
    Path agentFile = workspace.resolve("agents").resolve("cli-default-agent").resolve("AGENT.md");
    assertThat(agentFile).isRegularFile();
    assertThat(Files.readString(agentFile, StandardCharsets.UTF_8)).contains("model: mock-model");
  }

  @Test
  @DisplayName("profile create --persona 显式 --model 优先于 provider 默认模型")
  void profileCreateUsesExplicitModelOverDefault() throws Exception {
    writeProviderConfig(
        """
        sableos:
          providers:
            - name: mock
              type: mock
              default-model: default-model
        """);

    CliResult result =
        execute(
            "profile",
            "create",
            "cli-explicit-agent",
            "--persona",
            "general-assistant",
            "--provider",
            "mock",
            "--model",
            "explicit-model");

    assertThat(result.exitCode()).isZero();
    Path agentFile = workspace.resolve("agents").resolve("cli-explicit-agent").resolve("AGENT.md");
    assertThat(Files.readString(agentFile, StandardCharsets.UTF_8))
        .contains("model: explicit-model")
        .doesNotContain("model: default-model");
  }

  @Test
  @DisplayName("provider 未配置默认模型且省略 --model 时零写盘并退出非零")
  void profileCreateRejectsMissingDefaultModel() throws Exception {
    writeProviderConfig(
        """
        sableos:
          providers:
            - name: bare
              type: mock
        """);

    CliResult result =
        execute(
            "profile",
            "create",
            "cli-no-default-agent",
            "--persona",
            "general-assistant",
            "--provider",
            "bare");

    assertThat(result.exitCode()).isEqualTo(CommandLine.ExitCode.SOFTWARE);
    assertThat(result.output()).contains("PROVIDER_REQUIRED");
    assertThat(workspace.resolve("agents").resolve("cli-no-default-agent")).doesNotExist();
  }

  @Test
  @DisplayName("未登记 provider 在写入前被拒绝，非零退出且零 AGENT.md")
  void profileCreateRejectsUnregisteredProviderBeforeWriting() throws Exception {
    writeProviderConfig(
        """
        sableos:
          providers:
            - name: mock
              type: mock
              default-model: mock-model
        """);

    CliResult result =
        execute(
            "profile",
            "create",
            "ghost-agent",
            "--persona",
            "code-reviewer",
            "--provider",
            "ghost-provider",
            "--model",
            "ghost-model");

    assertThat(result.exitCode()).isEqualTo(CommandLine.ExitCode.SOFTWARE);
    assertThat(result.output()).contains("PROVIDER_REQUIRED", "ghost-provider");
    assertThat(workspace.resolve("agents").resolve("ghost-agent")).doesNotExist();
  }

  @Test
  @DisplayName("persona 域错误通过 CommandLine.execute 返回非零退出码")
  void personaFailuresReturnNonZeroExitCode() throws Exception {
    assertThat(execute("persona", "show", "ghost-persona").exitCode())
        .isEqualTo(CommandLine.ExitCode.SOFTWARE);
    assertThat(execute("persona", "delete", "code-reviewer", "--yes").exitCode())
        .isEqualTo(CommandLine.ExitCode.SOFTWARE);
    assertThat(execute("persona", "delete", "ghost-persona", "--yes").exitCode())
        .isEqualTo(CommandLine.ExitCode.SOFTWARE);
  }

  private void writeProviderConfig(String contents) throws Exception {
    Files.writeString(workspace.resolve("application.yaml"), contents, StandardCharsets.UTF_8);
  }

  private static CliResult execute(String... args) throws Exception {
    PrintStream originalOut = System.out;
    PrintStream originalErr = System.err;
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (PrintStream stream = new PrintStream(bytes, true, StandardCharsets.UTF_8)) {
      System.setOut(stream);
      System.setErr(stream);
      int exitCode = new CommandLine(new com.sableos.cli.SableOsCli()).execute(args);
      return new CliResult(exitCode, bytes.toString(StandardCharsets.UTF_8));
    } finally {
      System.setOut(originalOut);
      System.setErr(originalErr);
    }
  }

  private record CliResult(int exitCode, String output) {}

  @Test
  @DisplayName("profile create --persona 缺少 provider 时零写盘并返回错误")
  void profileCreateRequiresProvider() {
    ProfileCommand.CreateCommand command = new ProfileCommand.CreateCommand();
    command.name = "cli-invalid-agent";
    command.persona = "general-assistant";

    Integer exitCode = command.call();

    assertThat(exitCode).isEqualTo(CommandLine.ExitCode.SOFTWARE);
    assertThat(workspace.resolve("agents").resolve("cli-invalid-agent")).doesNotExist();
  }

  private static String capture(Callable<Integer> action) {
    PrintStream original = System.out;
    PrintStream originalErr = System.err;
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (PrintStream stream = new PrintStream(bytes, true, StandardCharsets.UTF_8)) {
      System.setOut(stream);
      System.setErr(stream);
      action.call();
    } catch (Exception e) {
      throw new AssertionError(e);
    } finally {
      System.setOut(original);
      System.setErr(originalErr);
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
