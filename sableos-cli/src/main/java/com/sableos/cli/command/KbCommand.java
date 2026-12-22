package com.sableos.cli.command;

import com.sableos.cli.SableOsRuntime;
import com.sableos.core.knowledge.KnowledgeBackend;
import com.sableos.core.knowledge.KnowledgeBase;
import com.sableos.core.knowledge.KnowledgeBindingService;
import com.sableos.core.knowledge.KnowledgeCreateRequest;
import com.sableos.core.knowledge.KnowledgeErrorCode;
import com.sableos.core.knowledge.KnowledgeException;
import com.sableos.core.knowledge.KnowledgeGeneration;
import com.sableos.core.knowledge.KnowledgeGenerationStatus;
import com.sableos.core.knowledge.KnowledgeHit;
import com.sableos.core.knowledge.KnowledgeIngestResult;
import com.sableos.core.knowledge.KnowledgeSearchRequest;
import com.sableos.core.knowledge.KnowledgeSearchResult;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/**
 * 知识库命令组：{@code sableos kb list/create/import/search/rebuild/delete}。
 *
 * <p><b>重命令</b>：知识库读写要真实解析器、Flyway 与 JPA，所以每个叶命令在调用时自启动 {@link SableOsRuntime}（Web 关闭）。 参数校验由
 * Picocli 在启动 Spring 之前完成；领域错误、导入失败、删除被引用等全部以非零退出码返回，避免脚本误判成功。
 */
@Command(
    name = "kb",
    description = "管理知识库、导入文档、检索与重建索引",
    mixinStandardHelpOptions = true,
    subcommands = {
      KbCommand.ListCommand.class,
      KbCommand.CreateCommand.class,
      KbCommand.ImportCommand.class,
      KbCommand.SearchCommand.class,
      KbCommand.RebuildCommand.class,
      KbCommand.DeleteCommand.class
    })
public class KbCommand implements Runnable {

  static final String LOG_TARGET_PROPERTY = "SABLEOS_LOG_TARGET";

  /** 一次命令生命周期内的知识库协作者；生产实现由 Spring 提供，测试可注入内存实现。 */
  interface KnowledgeSession extends AutoCloseable {
    KnowledgeBackend backend();

    KnowledgeBindingService bindings();

    @Override
    void close();
  }

  @FunctionalInterface
  interface KnowledgeSessionFactory {
    KnowledgeSession open();
  }

  static KnowledgeSessionFactory productionFactory() {
    return KbCommand::openSpringSession;
  }

  @Override
  public void run() {
    new CommandLine(this).usage(System.out);
  }

  private static KnowledgeSession openSpringSession() {
    String previousLogTarget = System.getProperty(LOG_TARGET_PROPERTY);
    System.setProperty(LOG_TARGET_PROPERTY, "System.err");
    ConfigurableApplicationContext context = null;
    try {
      context =
          new SpringApplicationBuilder(SableOsRuntime.class)
              .web(WebApplicationType.NONE)
              .bannerMode(Banner.Mode.OFF)
              .logStartupInfo(false)
              .registerShutdownHook(false)
              .run();
      ConfigurableApplicationContext active = context;
      KnowledgeBackend backend = context.getBean(KnowledgeBackend.class);
      KnowledgeBindingService bindings = context.getBean(KnowledgeBindingService.class);
      return new KnowledgeSession() {
        @Override
        public KnowledgeBackend backend() {
          return backend;
        }

        @Override
        public KnowledgeBindingService bindings() {
          return bindings;
        }

        @Override
        public void close() {
          active.close();
          restoreProperty(LOG_TARGET_PROPERTY, previousLogTarget);
        }
      };
    } catch (RuntimeException failure) {
      if (context != null) {
        context.close();
      }
      restoreProperty(LOG_TARGET_PROPERTY, previousLogTarget);
      throw failure;
    }
  }

  private static void restoreProperty(String key, String previous) {
    if (previous == null) {
      System.clearProperty(key);
    } else {
      System.setProperty(key, previous);
    }
  }

  private static String safe(String value) {
    return value == null ? "" : value.replaceAll("[\r\n]", "_");
  }

  private static int fail(KnowledgeException error) {
    System.err.println(error.code().name() + ": " + safe(error.getMessage()));
    return CommandLine.ExitCode.SOFTWARE;
  }

  private static int fail(String code, String message) {
    System.err.println(code + ": " + safe(message));
    return CommandLine.ExitCode.SOFTWARE;
  }

  /** 等待异步构建收口；只有 ACTIVE 代才算成功，FAILED/BUILDING 都按失败退出。 */
  private static int requireActive(KnowledgeBackend backend, KnowledgeGeneration generation) {
    if (generation == null) {
      return fail(KnowledgeErrorCode.INDEX_NOT_READY.name(), "索引代不存在");
    }
    KnowledgeGeneration latest = backend.awaitGeneration(generation.id());
    if (latest.status() != KnowledgeGenerationStatus.ACTIVE) {
      String reason =
          latest.errorSummary() == null || latest.errorSummary().isBlank()
              ? latest.status().name()
              : latest.errorSummary();
      return fail(KnowledgeErrorCode.INDEX_BUILD_FAILED.name(), reason);
    }
    return CommandLine.ExitCode.OK;
  }

  @Command(name = "list", description = "列出知识库", mixinStandardHelpOptions = true)
  static class ListCommand implements Callable<Integer> {

    private final KnowledgeSessionFactory sessions;

    ListCommand() {
      this(KbCommand.productionFactory());
    }

    ListCommand(KnowledgeSessionFactory sessions) {
      this.sessions = sessions;
    }

    @Override
    public Integer call() {
      try (KnowledgeSession session = sessions.open()) {
        List<KnowledgeBase> bases = session.backend().list();
        System.out.printf("%-28s %-24s %-10s %s%n", "ID", "NAME", "STATUS", "ACTIVE_GENERATION");
        for (KnowledgeBase base : bases) {
          System.out.printf(
              "%-28s %-24s %-10s %s%n",
              base.id(),
              base.name(),
              base.status(),
              base.activeGenerationId() == null ? "-" : base.activeGenerationId());
        }
        return CommandLine.ExitCode.OK;
      } catch (KnowledgeException error) {
        return fail(error);
      } catch (RuntimeException error) {
        return fail("KNOWLEDGE_COMMAND_FAILED", error.getMessage());
      }
    }
  }

  @Command(name = "create", description = "创建知识库", mixinStandardHelpOptions = true)
  static class CreateCommand implements Callable<Integer> {

    private final KnowledgeSessionFactory sessions;

    @Option(names = "--name", required = true, description = "知识库名称（唯一）")
    String name;

    @Option(names = "--id", description = "可选知识库 ID；缺省自动生成")
    String id;

    @Option(names = "--description", description = "描述")
    String description;

    @Option(names = "--embedding-provider", description = "已登记的 embedding provider 名称")
    String embeddingProvider;

    @Option(names = "--embedding-model", description = "embedding 模型名")
    String embeddingModel;

    @Option(names = "--embedding-dim", description = "向量维度")
    Integer embeddingDim;

    @Option(names = "--chunk-size", description = "分块大小（字符）")
    Integer chunkSize;

    @Option(names = "--chunk-overlap", description = "分块重叠（字符）")
    Integer chunkOverlap;

    CreateCommand() {
      this(KbCommand.productionFactory());
    }

    CreateCommand(KnowledgeSessionFactory sessions) {
      this.sessions = sessions;
    }

    @Override
    public Integer call() {
      try (KnowledgeSession session = sessions.open()) {
        KnowledgeBase created =
            session
                .backend()
                .create(
                    new KnowledgeCreateRequest(
                        id,
                        name,
                        description,
                        embeddingProvider,
                        embeddingModel,
                        embeddingDim,
                        chunkSize,
                        chunkOverlap));
        System.out.printf("created: %s (%s)%n", created.id(), created.name());
        return CommandLine.ExitCode.OK;
      } catch (KnowledgeException error) {
        return fail(error);
      } catch (RuntimeException error) {
        return fail("KNOWLEDGE_COMMAND_FAILED", error.getMessage());
      }
    }
  }

  @Command(name = "import", description = "从导入目录摄取文档", mixinStandardHelpOptions = true)
  static class ImportCommand implements Callable<Integer> {

    private final KnowledgeSessionFactory sessions;

    @Parameters(index = "0", description = "知识库 ID")
    String kbId;

    @Parameters(index = "1", description = "文档路径（必须位于知识库导入根目录内）")
    Path file;

    ImportCommand() {
      this(KbCommand.productionFactory());
    }

    ImportCommand(KnowledgeSessionFactory sessions) {
      this.sessions = sessions;
    }

    @Override
    public Integer call() {
      try (KnowledgeSession session = sessions.open()) {
        KnowledgeBackend backend = session.backend();
        KnowledgeIngestResult result = backend.ingest(kbId, file);
        if (!result.deduplicated()
            && result.generationId() != null
            && result.generationStatus() != KnowledgeGenerationStatus.ACTIVE) {
          KnowledgeGeneration generation = backend.awaitGeneration(result.generationId());
          if (generation.status() != KnowledgeGenerationStatus.ACTIVE) {
            String reason =
                generation.errorSummary() == null || generation.errorSummary().isBlank()
                    ? generation.status().name()
                    : generation.errorSummary();
            return fail(KnowledgeErrorCode.INDEX_BUILD_FAILED.name(), reason);
          }
        }
        System.out.printf(
            "document: %s sha256: %s deduplicated: %s chunkCount: %d%n",
            result.documentId(), result.sha256(), result.deduplicated(), result.chunkCount());
        return CommandLine.ExitCode.OK;
      } catch (KnowledgeException error) {
        return fail(error);
      } catch (RuntimeException error) {
        return fail("KNOWLEDGE_IMPORT_FAILED", error.getMessage());
      }
    }
  }

  @Command(name = "search", description = "调试检索知识库", mixinStandardHelpOptions = true)
  static class SearchCommand implements Callable<Integer> {

    private final KnowledgeSessionFactory sessions;

    @Parameters(index = "0", description = "知识库 ID")
    String kbId;

    @Parameters(index = "1", description = "检索问题")
    String query;

    @Option(names = "--top-k", description = "返回条数（1..20）")
    Integer topK;

    SearchCommand() {
      this(KbCommand.productionFactory());
    }

    SearchCommand(KnowledgeSessionFactory sessions) {
      this.sessions = sessions;
    }

    @Override
    public Integer call() {
      try (KnowledgeSession session = sessions.open()) {
        KnowledgeSearchResult result =
            session.backend().search(new KnowledgeSearchRequest(kbId, query, topK));
        System.out.printf(
            "kb: %s generation: %s degraded: %s hits: %d elapsedMs: %d%n",
            result.kbId(),
            result.generationId() == null ? "-" : result.generationId(),
            result.degraded(),
            result.hits().size(),
            result.elapsedMillis());
        for (KnowledgeHit hit : result.hits()) {
          System.out.printf(
              Locale.ROOT,
              "%s score=%.6f%n  %s%n",
              hit.citation(),
              hit.score(),
              preview(hit.chunk().content()));
        }
        if (result.degraded()) {
          System.out.println(
              "degraded=true reason="
                  + (result.degradeReason() == null
                      ? "EMBEDDING_UNAVAILABLE"
                      : result.degradeReason().name()));
        }
        return CommandLine.ExitCode.OK;
      } catch (KnowledgeException error) {
        return fail(error);
      } catch (RuntimeException error) {
        return fail("KNOWLEDGE_SEARCH_FAILED", error.getMessage());
      }
    }

    private static String preview(String content) {
      String normalized = content == null ? "" : content.replaceAll("[\\r\\n]", " ");
      return normalized.length() <= 200 ? normalized : normalized.substring(0, 200) + "…";
    }
  }

  @Command(name = "rebuild", description = "重建索引并等待原子切代", mixinStandardHelpOptions = true)
  static class RebuildCommand implements Callable<Integer> {

    private final KnowledgeSessionFactory sessions;

    @Parameters(index = "0", description = "知识库 ID")
    String kbId;

    RebuildCommand() {
      this(KbCommand.productionFactory());
    }

    RebuildCommand(KnowledgeSessionFactory sessions) {
      this.sessions = sessions;
    }

    @Override
    public Integer call() {
      try (KnowledgeSession session = sessions.open()) {
        KnowledgeBackend backend = session.backend();
        KnowledgeGeneration started = backend.rebuild(kbId);
        int exitCode = requireActive(backend, started);
        if (exitCode != CommandLine.ExitCode.OK) {
          return exitCode;
        }
        KnowledgeGeneration latest = backend.awaitGeneration(started.id());
        System.out.printf(
            "rebuilt: %s generationNo: %d status: %s chunks: %d%n",
            latest.id(), latest.generationNo(), latest.status(), latest.chunkCount());
        return CommandLine.ExitCode.OK;
      } catch (KnowledgeException error) {
        return fail(error);
      } catch (RuntimeException error) {
        return fail("KNOWLEDGE_REBUILD_FAILED", error.getMessage());
      }
    }
  }

  @Command(
      name = "delete",
      description = "删除知识库（--yes 确认；被 Agent 引用时拒绝）",
      mixinStandardHelpOptions = true)
  static class DeleteCommand implements Callable<Integer> {

    private final KnowledgeSessionFactory sessions;

    @Parameters(index = "0", description = "知识库 ID")
    String kbId;

    @Option(
        names = {"-y", "--yes"},
        description = "确认删除")
    boolean confirmed;

    DeleteCommand() {
      this(KbCommand.productionFactory());
    }

    DeleteCommand(KnowledgeSessionFactory sessions) {
      this.sessions = sessions;
    }

    @Override
    public Integer call() {
      if (!confirmed) {
        System.err.println("删除知识库需要 --yes 确认：" + safe(kbId));
        return CommandLine.ExitCode.SOFTWARE;
      }
      try (KnowledgeSession session = sessions.open()) {
        KnowledgeBackend backend = session.backend();
        if (backend.find(kbId).isEmpty()) {
          return fail(KnowledgeErrorCode.KNOWLEDGE_BASE_NOT_FOUND.name(), "知识库不存在：" + kbId);
        }
        List<String> boundAgents = session.bindings().boundAgents(kbId);
        if (!boundAgents.isEmpty()) {
          return fail(
              KnowledgeErrorCode.KNOWLEDGE_BASE_IN_USE.name(),
              "知识库仍被 Agent 引用：" + String.join(", ", boundAgents));
        }
        backend.delete(kbId);
        System.out.printf("deleted: %s%n", kbId);
        return CommandLine.ExitCode.OK;
      } catch (KnowledgeException error) {
        return fail(error);
      } catch (RuntimeException error) {
        return fail("KNOWLEDGE_DELETE_FAILED", error.getMessage());
      }
    }
  }
}
