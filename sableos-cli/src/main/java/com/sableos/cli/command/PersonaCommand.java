package com.sableos.cli.command;

import com.sableos.core.agent.AgentLoader;
import com.sableos.core.agent.AgentStore;
import com.sableos.core.security.Principal;
import com.sableos.persona.Persona;
import com.sableos.persona.PersonaBoundaryValidator;
import com.sableos.persona.PersonaException;
import com.sableos.persona.PersonaInstantiator;
import com.sableos.persona.PersonaListing;
import com.sableos.persona.PersonaMarkdownCodec;
import com.sableos.persona.PersonaPresetCatalog;
import com.sableos.persona.PersonaQuery;
import com.sableos.persona.PersonaService;
import com.sableos.persona.PersonaSource;
import com.sableos.persona.PersonaStore;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** 轻命令组：{@code persona list/show/create/delete}，零 Spring。 */
@Command(
    name = "persona",
    description = "浏览内置人格、维护自定义人格",
    mixinStandardHelpOptions = true,
    subcommands = {
      PersonaCommand.ListCommand.class,
      PersonaCommand.ShowCommand.class,
      PersonaCommand.CreateCommand.class,
      PersonaCommand.DeleteCommand.class
    })
public class PersonaCommand implements Runnable {

  @Override
  public void run() {
    new picocli.CommandLine(this).usage(System.out);
  }

  static PersonaService personaService(CliProviders providers) {
    Path workspace = Workspace.root();
    PersonaPresetCatalog catalog = new PersonaPresetCatalog();
    PersonaBoundaryValidator validator =
        new PersonaBoundaryValidator(
            workspace.resolve("personas"), PersonaMarkdownCodec.DEFAULT_MAX_FILE_BYTES);
    PersonaStore store = new PersonaStore(validator);
    PersonaInstantiator instantiator = new PersonaInstantiator(null, providers.defaultModels());
    AgentLoader agentLoader =
        new AgentLoader(workspace.resolve("agents"), providers.names(), java.util.Set.of());
    AgentStore agentStore = new AgentStore(workspace);
    return PersonaService.local(catalog, store, instantiator, agentLoader, agentStore);
  }

  static PersonaService personaService() {
    return personaService(CliProviders.of(java.util.List.of()));
  }

  private static PersonaSource parseSource(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    try {
      return PersonaSource.valueOf(value.trim().toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("--source 只允许 builtin 或 custom", e);
    }
  }

  private static void printFailure(PersonaException error) {
    System.err.println(error.code().name() + ": " + safe(error.getMessage()));
  }

  private static String safe(String value) {
    return value == null ? "" : value.replaceAll("[\r\n]", "_");
  }

  @Command(name = "list", description = "列出内置与自定义人格", mixinStandardHelpOptions = true)
  static class ListCommand implements Callable<Integer> {

    @Option(names = "--source", description = "来源：builtin 或 custom")
    String source;

    @Option(names = "--category", description = "按分类筛选")
    String category;

    @Option(names = "--keyword", description = "按 id / 名称 / 摘要 / 标签筛选")
    String keyword;

    @Override
    public Integer call() {
      try {
        PersonaQuery query = new PersonaQuery(parseSource(source), category, keyword);
        PersonaListing listing = personaService().list(Principal.ANONYMOUS, query);
        System.out.printf(
            "%-22s %-14s %-8s %-9s %s%n", "ID", "CATEGORY", "SOURCE", "READONLY", "NAME");
        for (Persona persona : listing.items()) {
          System.out.printf(
              "%-22s %-14s %-8s %-9s %s%n",
              persona.id(),
              persona.category(),
              persona.source(),
              persona.readonly(),
              persona.name());
        }
        for (com.sableos.persona.PersonaDiagnostic diagnostic : listing.diagnostics()) {
          System.err.printf(
              "WARN %s %s: %s%n",
              safe(diagnostic.id()), safe(diagnostic.code()), safe(diagnostic.message()));
        }
        return CommandLine.ExitCode.OK;
      } catch (PersonaException e) {
        printFailure(e);
      } catch (IllegalArgumentException e) {
        System.err.println(safe(e.getMessage()));
      }
      return CommandLine.ExitCode.SOFTWARE;
    }
  }

  @Command(name = "show", description = "显示人格详情与模板正文", mixinStandardHelpOptions = true)
  static class ShowCommand implements Callable<Integer> {

    @Parameters(index = "0", description = "人格 id")
    String id;

    @Override
    public Integer call() {
      try {
        Persona persona = personaService().get(Principal.ANONYMOUS, id);
        System.out.printf("id: %s%n", persona.id());
        System.out.printf("name: %s%n", persona.name());
        System.out.printf("category: %s%n", persona.category());
        System.out.printf("source: %s%n", persona.source());
        System.out.printf("readonly: %s%n", persona.readonly());
        System.out.printf("version: %s%n", persona.version());
        System.out.printf("tags: %s%n", String.join(", ", persona.tags()));
        System.out.printf("summary: %s%n", persona.summary());
        System.out.printf("recommended_tools: %s%n", String.join(", ", persona.recommendedTools()));
        System.out.printf("recommended_settings: %s%n", persona.recommendedSettings());
        System.out.println();
        System.out.println(persona.body());
        return CommandLine.ExitCode.OK;
      } catch (PersonaException e) {
        printFailure(e);
      }
      return CommandLine.ExitCode.SOFTWARE;
    }
  }

  @Command(
      name = "create",
      description = "从一份完整 PERSONA.md 创建自定义人格",
      mixinStandardHelpOptions = true)
  static class CreateCommand implements Callable<Integer> {

    @Parameters(index = "0", description = "人格 id（必须与 frontmatter.id 一致）")
    String id;

    @Option(names = "--file", required = true, description = "PERSONA.md 路径")
    Path file;

    @Override
    public Integer call() {
      try {
        String content = Files.readString(file, StandardCharsets.UTF_8);
        Persona persona = personaService().createFromMarkdown(Principal.ANONYMOUS, id, content);
        System.out.printf("已创建自定义人格：%s（%s）%n", persona.id(), persona.name());
        return CommandLine.ExitCode.OK;
      } catch (IOException e) {
        System.err.println("读取人格文件失败: " + safe(e.getMessage()));
      } catch (PersonaException e) {
        printFailure(e);
      }
      return CommandLine.ExitCode.SOFTWARE;
    }
  }

  @Command(name = "delete", description = "删除自定义人格（需 --yes 确认）", mixinStandardHelpOptions = true)
  static class DeleteCommand implements Callable<Integer> {

    @Parameters(index = "0", description = "人格 id")
    String id;

    @Option(
        names = {"-y", "--yes"},
        description = "确认删除")
    boolean confirmed;

    @Override
    public Integer call() {
      if (!confirmed) {
        System.out.printf("将删除自定义人格 %s。重新运行并加 --yes 确认。%n", safe(id));
        return CommandLine.ExitCode.OK;
      }
      try {
        personaService().delete(Principal.ANONYMOUS, id);
        System.out.printf("已删除自定义人格：%s%n", id);
        return CommandLine.ExitCode.OK;
      } catch (PersonaException e) {
        printFailure(e);
      }
      return CommandLine.ExitCode.SOFTWARE;
    }
  }
}
