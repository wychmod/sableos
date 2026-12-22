package com.sableos.cli.command;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.sableos.core.knowledge.KnowledgeBackend;
import com.sableos.core.knowledge.KnowledgeBase;
import com.sableos.core.knowledge.KnowledgeBaseStatus;
import com.sableos.core.knowledge.KnowledgeBindingService;
import com.sableos.core.knowledge.KnowledgeChunk;
import com.sableos.core.knowledge.KnowledgeDegradeReason;
import com.sableos.core.knowledge.KnowledgeErrorCode;
import com.sableos.core.knowledge.KnowledgeException;
import com.sableos.core.knowledge.KnowledgeGeneration;
import com.sableos.core.knowledge.KnowledgeGenerationStatus;
import com.sableos.core.knowledge.KnowledgeHashes;
import com.sableos.core.knowledge.KnowledgeHit;
import com.sableos.core.knowledge.KnowledgeIngestResult;
import com.sableos.core.knowledge.KnowledgeSearchRequest;
import com.sableos.core.knowledge.KnowledgeSearchResult;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/** 063 T018：kb 六命令的成功与全失败路径退出码。 */
class KbCommandTest {

  private static final Instant NOW = Instant.parse("2026-12-22T00:00:00Z");

  private final PrintStream originalOut = System.out;
  private final PrintStream originalErr = System.err;

  private KnowledgeBackend backend;
  private KnowledgeBindingService bindings;
  private KbCommand.KnowledgeSessionFactory sessions;

  @TempDir Path tempDir;

  @BeforeEach
  void setUp() {
    backend = mock(KnowledgeBackend.class);
    bindings = mock(KnowledgeBindingService.class);
    sessions =
        () ->
            new KbCommand.KnowledgeSession() {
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
                // no-op test session
              }
            };
  }

  @AfterEach
  void restoreStreams() {
    System.setOut(originalOut);
    System.setErr(originalErr);
  }

  @Test
  @DisplayName("list/create 成功退出 0")
  void listAndCreateSucceed() {
    KnowledgeBase base = base("kb_eng", "eng-kb");
    when(backend.list()).thenReturn(List.of(base));
    when(backend.create(any())).thenReturn(base);

    ExecResult listed = execute(new KbCommand.ListCommand(sessions));
    assertThat(listed.exitCode()).isZero();
    assertThat(listed.output()).contains("kb_eng", "eng-kb");

    ExecResult created = execute(new KbCommand.CreateCommand(sessions), "--name", "eng-kb");
    assertThat(created.exitCode()).isZero();
    assertThat(created.output()).contains("created: kb_eng");
  }

  @Test
  @DisplayName("create 领域冲突返回非零并打印稳定原因码")
  void createConflictIsNonZero() {
    when(backend.create(any()))
        .thenThrow(
            new KnowledgeException(KnowledgeErrorCode.KNOWLEDGE_BASE_NAME_CONFLICT, "名称已存在"));
    ExecResult result = execute(new KbCommand.CreateCommand(sessions), "--name", "duplicate");

    assertThat(result.exitCode()).isEqualTo(CommandLine.ExitCode.SOFTWARE);
    assertThat(result.output()).contains("KNOWLEDGE_BASE_NAME_CONFLICT");
  }

  @Test
  @DisplayName("import 构建成功退出 0；构建失败退出非零")
  void importSuccessAndBuildFailure() {
    Path file = tempDir.resolve("guide.md");
    when(backend.ingest(eq("kb_eng"), any(Path.class)))
        .thenReturn(
            new KnowledgeIngestResult(
                "kb_eng",
                "doc-1",
                "sha-1",
                false,
                "kgen_2",
                KnowledgeGenerationStatus.BUILDING,
                3));
    when(backend.awaitGeneration("kgen_2"))
        .thenReturn(generation("kgen_2", KnowledgeGenerationStatus.ACTIVE, null));

    ExecResult imported = execute(new KbCommand.ImportCommand(sessions), "kb_eng", file.toString());
    assertThat(imported.exitCode()).isZero();
    assertThat(imported.output()).contains("doc-1", "deduplicated: false");

    when(backend.awaitGeneration("kgen_3"))
        .thenReturn(generation("kgen_3", KnowledgeGenerationStatus.FAILED, "embedding down"));
    when(backend.ingest(eq("kb_eng"), any(Path.class)))
        .thenReturn(
            new KnowledgeIngestResult(
                "kb_eng",
                "doc-2",
                "sha-2",
                false,
                "kgen_3",
                KnowledgeGenerationStatus.BUILDING,
                1));

    ExecResult failed = execute(new KbCommand.ImportCommand(sessions), "kb_eng", file.toString());
    assertThat(failed.exitCode()).isEqualTo(CommandLine.ExitCode.SOFTWARE);
    assertThat(failed.output()).contains("INDEX_BUILD_FAILED", "embedding down");
  }

  @Test
  @DisplayName("import 缺少参数由 Picocli 返回 2，且不打开知识库会话")
  void importMissingArgumentsIsUsageError() {
    ExecResult result = execute(new KbCommand.ImportCommand(sessions), "kb_eng");

    assertThat(result.exitCode()).isEqualTo(CommandLine.ExitCode.USAGE);
    verify(backend, never()).ingest(any(), any());
  }

  @Test
  @DisplayName("search 成功输出引用；后端异常非零")
  void searchSuccessAndFailure() {
    KnowledgeChunk chunk =
        new KnowledgeChunk(
            "chk-1",
            "kb_eng",
            "kgen_1",
            "doc-1",
            "guide.md",
            "Guide",
            "Intro",
            0,
            1,
            2,
            null,
            null,
            "restart the service",
            4,
            KnowledgeHashes.sha256Hex("restart the service"));
    when(backend.search(any(KnowledgeSearchRequest.class)))
        .thenReturn(
            new KnowledgeSearchResult(
                "kb_eng",
                "kgen_1",
                false,
                null,
                List.of(new KnowledgeHit(chunk, 0.5d, 1, 1, "rrfScore=0.5")),
                2));

    ExecResult found = execute(new KbCommand.SearchCommand(sessions), "kb_eng", "restart");
    assertThat(found.exitCode()).isZero();
    assertThat(found.output()).contains("[kb_eng:guide.md#0]", "restart the service");

    when(backend.search(any(KnowledgeSearchRequest.class)))
        .thenThrow(new KnowledgeException(KnowledgeErrorCode.SEARCH_FAILED, "backend down"));
    ExecResult failed = execute(new KbCommand.SearchCommand(sessions), "kb_eng", "restart");
    assertThat(failed.exitCode()).isEqualTo(CommandLine.ExitCode.SOFTWARE);
    assertThat(failed.output()).contains("SEARCH_FAILED");
  }

  @Test
  @DisplayName("search 降级结果仍成功，并打印 degraded 尾行")
  void degradedSearchIsStillSuccess() {
    when(backend.search(any(KnowledgeSearchRequest.class)))
        .thenReturn(
            new KnowledgeSearchResult(
                "kb_eng",
                "kgen_1",
                true,
                KnowledgeDegradeReason.EMBEDDING_NOT_CONFIGURED,
                List.of(),
                1));

    ExecResult result = execute(new KbCommand.SearchCommand(sessions), "kb_eng", "anything");

    assertThat(result.exitCode()).isZero();
    assertThat(result.output()).contains("degraded=true", "EMBEDDING_NOT_CONFIGURED");
  }

  @Test
  @DisplayName("rebuild 成功 0；失败代非零")
  void rebuildSuccessAndFailure() {
    when(backend.rebuild("kb_eng"))
        .thenReturn(generation("kgen_2", KnowledgeGenerationStatus.BUILDING, null));
    when(backend.awaitGeneration("kgen_2"))
        .thenReturn(generation("kgen_2", KnowledgeGenerationStatus.ACTIVE, null));

    ExecResult rebuilt = execute(new KbCommand.RebuildCommand(sessions), "kb_eng");
    assertThat(rebuilt.exitCode()).isZero();
    assertThat(rebuilt.output()).contains("rebuilt: kgen_2");

    when(backend.rebuild("kb_eng"))
        .thenReturn(generation("kgen_3", KnowledgeGenerationStatus.BUILDING, null));
    when(backend.awaitGeneration("kgen_3"))
        .thenReturn(generation("kgen_3", KnowledgeGenerationStatus.FAILED, "bad vectors"));

    ExecResult failed = execute(new KbCommand.RebuildCommand(sessions), "kb_eng");
    assertThat(failed.exitCode()).isEqualTo(CommandLine.ExitCode.SOFTWARE);
    assertThat(failed.output()).contains("INDEX_BUILD_FAILED", "bad vectors");
  }

  @Test
  @DisplayName("delete 被引用返回非零并列出 boundAgents，且不调用 delete")
  void deleteInUseIsNonZero() {
    when(backend.find("kb_eng")).thenReturn(Optional.of(base("kb_eng", "eng-kb")));
    when(bindings.boundAgents("kb_eng")).thenReturn(List.of("eng-agent", "review-agent"));

    ExecResult result = execute(new KbCommand.DeleteCommand(sessions), "kb_eng", "--yes");

    assertThat(result.exitCode()).isEqualTo(CommandLine.ExitCode.SOFTWARE);
    assertThat(result.output()).contains("KNOWLEDGE_BASE_IN_USE", "eng-agent", "review-agent");
    verify(backend, never()).delete("kb_eng");
  }

  @Test
  @DisplayName("delete 未引用成功；未确认、缺失、后端异常均非零")
  void deleteSuccessAndFailurePaths() {
    when(backend.find("kb_eng")).thenReturn(Optional.of(base("kb_eng", "eng-kb")));
    when(bindings.boundAgents("kb_eng")).thenReturn(List.of());

    ExecResult deleted = execute(new KbCommand.DeleteCommand(sessions), "kb_eng", "--yes");
    assertThat(deleted.exitCode()).isZero();
    verify(backend).delete("kb_eng");

    ExecResult unconfirmed = execute(new KbCommand.DeleteCommand(sessions), "kb_eng");
    assertThat(unconfirmed.exitCode()).isEqualTo(CommandLine.ExitCode.SOFTWARE);
    assertThat(unconfirmed.output()).contains("--yes");

    when(backend.find("ghost")).thenReturn(Optional.empty());
    ExecResult missing = execute(new KbCommand.DeleteCommand(sessions), "ghost", "--yes");
    assertThat(missing.exitCode()).isEqualTo(CommandLine.ExitCode.SOFTWARE);
    assertThat(missing.output()).contains("KNOWLEDGE_BASE_NOT_FOUND");
  }

  @Test
  @DisplayName("打开会话失败（如数据库不可用）也返回非零")
  void sessionOpenFailureIsNonZero() {
    KbCommand.ListCommand command =
        new KbCommand.ListCommand(
            () -> {
              throw new IllegalStateException("database unavailable");
            });

    ExecResult result = execute(command);

    assertThat(result.exitCode()).isEqualTo(CommandLine.ExitCode.SOFTWARE);
    assertThat(result.output()).contains("KNOWLEDGE_COMMAND_FAILED", "database unavailable");
  }

  private ExecResult execute(Callable<Integer> command, String... args) {
    ByteArrayOutputStream combined = new ByteArrayOutputStream();
    try (PrintStream stream = new PrintStream(combined, true, StandardCharsets.UTF_8)) {
      System.setOut(stream);
      System.setErr(stream);
      CommandLine line = new CommandLine(command);
      line.setOut(new PrintWriter(stream, true));
      line.setErr(new PrintWriter(stream, true));
      int exitCode = line.execute(args);
      return new ExecResult(exitCode, combined.toString(StandardCharsets.UTF_8));
    }
  }

  private static KnowledgeBase base(String id, String name) {
    return new KnowledgeBase(
        id,
        name,
        "docs",
        null,
        null,
        null,
        800,
        120,
        "kgen_1",
        KnowledgeBaseStatus.READY,
        NOW,
        NOW);
  }

  private static KnowledgeGeneration generation(
      String id, KnowledgeGenerationStatus status, String errorSummary) {
    return new KnowledgeGeneration(
        id,
        "kb_eng",
        2L,
        status,
        64,
        1,
        3,
        errorSummary,
        NOW,
        status == KnowledgeGenerationStatus.ACTIVE ? NOW : null);
  }

  private record ExecResult(int exitCode, String output) {}
}
