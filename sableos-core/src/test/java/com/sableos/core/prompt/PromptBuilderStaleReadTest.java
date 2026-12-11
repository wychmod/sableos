package com.sableos.core.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.context.ContextLoader;
import com.sableos.core.filechange.FilePaths;
import com.sableos.core.filechange.ReadFileVersionTag;
import com.sableos.core.filechange.ReadVersionRecord;
import com.sableos.core.memory.MemoryProvider;
import com.sableos.core.profile.Profile;
import com.sableos.core.provider.ChatMessage;
import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.session.Session;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolCatalog;
import com.sableos.core.tool.ToolResult;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 044 验收：旧 {@code read_file} 结果与当前文件内容的区分。
 *
 * <p>覆盖四态（未变 / 同长度修改 / 删除 / 缺版本记录）、「{@code a + b} → {@code a - b}」追问场景、同一路径一次组装只核验一次、 以及「未变更时
 * prompt 与 044 之前逐字节一致」的回归。
 *
 * <p>用真实的文件 + 真实哈希（{@link FilePaths#sha256}），断言到模型可见消息正文；核验器用真实的 {@link FilePaths} 口径实现（生产实现位于
 * {@code sableos-tool}，core 不依赖它）。
 */
class PromptBuilderStaleReadTest {

  private static final String TOOL = "read_file";

  @TempDir Path agentsDir;
  @TempDir Path bootstrapDir;
  @TempDir Path skillsRoot;
  @TempDir Path workDir;

  private ContextLoader contextLoader;

  @BeforeEach
  void setUp() throws IOException {
    Path dir = agentsDir.resolve("coder");
    Files.createDirectories(dir);
    Files.writeString(dir.resolve("AGENT.md"), "你是代码助手。", StandardCharsets.UTF_8);
    contextLoader = new ContextLoader(agentsDir, bootstrapDir, skillsRoot);
  }

  @Test
  @DisplayName("文件未变：剥离版本元信息后与 044 之前逐字节一致（不加任何标注）")
  void unchangedFile_keepsPromptByteIdentical() throws IOException {
    Path file = workDir.resolve("calc.txt");
    Files.writeString(file, "return a + b;\n");

    String readContent = readFileResult(file);
    CountingFileSystemChecker checker = new CountingFileSystemChecker();

    Session session = sessionWithRead(file, readContent);
    String withChecker = flatten(builder(checker).buildWithBudget(session, profile()));
    String withoutChecker = flatten(legacyBuilder().buildWithBudget(session, profile()));

    assertThat(withChecker).isEqualTo(withoutChecker);
    assertThat(withChecker).doesNotContain(StaleReadNotice.CHANGED_PREFIX);
    assertThat(withChecker).doesNotContain(StaleReadNotice.UNVERIFIABLE_PREFIX);
    assertThat(ReadFileVersionTag.MARKER).isNotIn(withChecker);
    assertThat(checker.calls.get()).as("未变更也要核验一次（只是不加标注）").isEqualTo(1);
  }

  @Test
  @DisplayName("同长度修改：哈希变化但字节数不变，旧结果标历史版本，重新读取拿到新内容")
  void sameLengthEdit_marksHistoryAndRereadGetsNewContent() throws IOException {
    Path file = workDir.resolve("calc.txt");
    Files.writeString(file, "a + b");
    String firstRead = readFileResult(file);

    Session session = sessionWithRead(file, firstRead);
    // 外部把 return a + b 改成 return a - b（长度相同）
    Files.writeString(file, "a - b");
    String secondRead = readFileResult(file);

    PromptBuilder builder = builder(new FileSystemChecker());
    String content = flatten(builder.buildWithBudget(session, profile()));

    assertThat(content).contains(StaleReadNotice.CHANGED_PREFIX);
    assertThat(content).as("原读取内容仍保留（历史版本）").contains("a + b");
    assertThat(content).doesNotContain(ReadFileVersionTag.MARKER, "元信息被剥离");
    // 重新读取能拿到新内容
    assertThat(secondRead).contains("a - b");
    assertThat(content).doesNotContain("a - b", "旧结果不自动变成新内容，模型需要重新读取");
  }

  @Test
  @DisplayName("文件删除：旧结果标「已删除」，原文保留")
  void deletedFile_marksDeleted() throws IOException {
    Path file = workDir.resolve("gone.txt");
    Files.writeString(file, "temporary content\n");
    String readContent = readFileResult(file);
    Files.delete(file);

    Session session = sessionWithRead(file, readContent);
    String content = flatten(builder(new FileSystemChecker()).buildWithBudget(session, profile()));

    assertThat(content).contains(StaleReadNotice.DELETED_PREFIX);
    assertThat(content).contains("temporary content");
  }

  @Test
  @DisplayName("旧会话缺少版本记录：原样进入上下文，不读盘、不加标注")
  void legacyResultWithoutMetadata_isUntouched() {
    Session session = new Session("s-legacy", "coder", "web", "alice");
    session.appendUserMessage("文件返回什么？");
    session.appendAssistantMessage(
        new ProviderResponse(null, List.of(new ToolCallRequest("call-old", TOOL, "{}")), null));
    session.appendToolResult("call-old", TOOL, ToolResult.success("     1\treturn a + b"));

    CountingFileSystemChecker checker = new CountingFileSystemChecker();
    String content = flatten(builder(checker).buildWithBudget(session, profile()));

    assertThat(content).contains("Tool[read_file]:      1\treturn a + b");
    assertThat(content).doesNotContain(StaleReadNotice.UNVERIFIABLE_PREFIX);
    assertThat(checker.calls.get()).as("旧会话没有版本记录，不读盘").isZero();
  }

  @Test
  @DisplayName("无法核验版本（无权读取 / 读不到）：标「无法确认版本」，不是「未变」")
  void unverifiableVersion_marksUnverifiable() throws IOException {
    Path file = workDir.resolve("locked.txt");
    Files.writeString(file, "secret\n");
    String readContent = readFileResult(file);

    Session session = sessionWithRead(file, readContent);
    // 核验器读不到（模拟权限收回）
    PromptBuilder builder = builder(path -> ReadStalenessChecker.CurrentFile.unverifiable());
    String content = flatten(builder.buildWithBudget(session, profile()));

    assertThat(content).contains(StaleReadNotice.UNVERIFIABLE_PREFIX);
    assertThat(content).doesNotContain(StaleReadNotice.CHANGED_PREFIX);
  }

  @Test
  @DisplayName("同一路径一次组装只核验一次；同一路径两个版本各自判断")
  void samePathIsProbedOncePerAssembly() throws IOException {
    Path file = workDir.resolve("twice.txt");
    Files.writeString(file, "v1\n");
    String firstRead = readFileResult(file);
    Files.writeString(file, "v2\n");
    String secondRead = readFileResult(file);
    // 外部再改一次：两次读取都已过期
    Files.writeString(file, "v3\n");

    Session session = new Session("s-twice", "coder", "web", "alice");
    session.appendUserMessage("两次读取");
    session.appendAssistantMessage(
        new ProviderResponse(
            null,
            List.of(
                new ToolCallRequest("call-1", TOOL, "{}"),
                new ToolCallRequest("call-2", TOOL, "{}")),
            null));
    session.appendToolResult("call-1", TOOL, ToolResult.success(firstRead));
    session.appendToolResult("call-2", TOOL, ToolResult.success(secondRead));

    CountingFileSystemChecker checker = new CountingFileSystemChecker();
    String content = flatten(builder(checker).buildWithBudget(session, profile()));

    assertThat(checker.calls.get()).as("同一路径一次组装只核验一次").isEqualTo(1);
    assertThat(content).contains(StaleReadNotice.CHANGED_PREFIX);
    assertThat(content.split(java.util.regex.Pattern.quote(StaleReadNotice.CHANGED_PREFIX), -1))
        .as("两条读取都判为历史版本")
        .hasSize(3);
  }

  @Test
  @DisplayName("被预算整组跳过的历史单元不核验：只对真正进入上下文的读取结果读盘")
  void skippedUnitsAreNotProbed() throws IOException {
    // 三轮「用户提问 → 工具调用 → 结果」，每轮一个独立历史单元、各含一条很长的 read_file 结果。
    // 小窗口下只能装下最后一轮，更早的整组跳过。
    Session session = new Session("s-skip", "coder", "web", "alice");
    List<Path> files = new java.util.ArrayList<>();
    for (int i = 1; i <= 3; i++) {
      Path file = workDir.resolve("bulk-" + i + ".txt");
      Files.writeString(file, "line\n".repeat(400));
      files.add(file);
      session.appendUserMessage("读文件 " + i);
      session.appendAssistantMessage(
          new ProviderResponse(null, List.of(new ToolCallRequest("call-" + i, TOOL, "{}")), null));
      session.appendToolResult("call-" + i, TOOL, ToolResult.success(readFileResult(file)));
    }
    // 最后一个用户任务是「现在返回什么」，它之前的都是历史。
    session.appendUserMessage("现在返回什么？");

    CountingFileSystemChecker checker = new CountingFileSystemChecker();
    PromptBuildResult result = builder(checker, tinyWindow()).buildWithBudget(session, profile());
    String content = flatten(result);

    // 预算确实在起作用：更早的单元没有进入上下文。
    assertThat(content).doesNotContain("bulk-1.txt");
    // 关键断言：被整组跳过的单元不该在试探阶段读盘。包装得下的只有最新那条，故恰好 1 次。
    assertThat(checker.calls.get()).as("只为真正进入上下文的 read_file 结果读盘").isEqualTo(1);
  }

  @Test
  @DisplayName("工具配对保留：状态说明不拆散 ASSISTANT(toolCalls) 与 TOOL 结果")
  void pairingIsPreserved() throws IOException {
    Path file = workDir.resolve("pair.txt");
    Files.writeString(file, "old\n");
    String readContent = readFileResult(file);
    Files.writeString(file, "new\n");

    Session session = sessionWithRead(file, readContent);
    List<ChatMessage> messages =
        builder(new FileSystemChecker()).buildWithBudget(session, profile()).request().messages();

    assertThat(messages.get(0).role()).isEqualTo(ChatMessage.Role.SYSTEM);
    ChatMessage assistant =
        messages.stream()
            .filter(m -> m.role() == ChatMessage.Role.ASSISTANT && !m.toolCalls().isEmpty())
            .findFirst()
            .orElseThrow();
    assertThat(assistant.toolCalls()).extracting(ToolCallRequest::id).containsExactly("call-1");
    ChatMessage toolResult =
        messages.stream()
            .filter(m -> m.role() == ChatMessage.Role.TOOL_RESULT)
            .findFirst()
            .orElseThrow();
    assertThat(toolResult.toolCallId()).isEqualTo("call-1");
    assertThat(toolResult.content()).contains(StaleReadNotice.CHANGED_PREFIX);
  }

  // ---------- 夹具 ----------

  /** 造一条真实的 read_file 结果：正文 + 044 版本元信息（与 FileTools 追加的格式一致）。 */
  private String readFileResult(Path file) throws IOException {
    String body = "     1\t" + Files.readString(file).stripTrailing();
    String realPath = FilePaths.normalize(FilePaths.resolveRealPath(file.toAbsolutePath()));
    long size = Files.size(file);
    ReadVersionRecord record =
        new ReadVersionRecord(
            file.toString(),
            realPath,
            1,
            1,
            FilePaths.sha256(FilePaths.resolveRealPath(file.toAbsolutePath())),
            size,
            Instant.now(),
            "call-1");
    return ReadFileVersionTag.append(body, record);
  }

  private static Session sessionWithRead(Path file, String readContent) {
    Session session = new Session("s-1", "coder", "web", "alice");
    session.appendUserMessage("这个文件现在返回什么？");
    session.appendAssistantMessage(
        new ProviderResponse(null, List.of(new ToolCallRequest("call-1", TOOL, "{}")), null));
    session.appendToolResult("call-1", TOOL, ToolResult.success(readContent));
    return session;
  }

  private PromptBuilder builder(ReadStalenessChecker checker) {
    return builder(checker, ContextBudgetPolicy.defaults());
  }

  private PromptBuilder builder(ReadStalenessChecker checker, ContextBudgetPolicy policy) {
    return new PromptBuilder(
        contextLoader,
        new EmptyCatalog(),
        (MemoryProvider) p -> null,
        java.time.ZoneOffset.UTC,
        policy,
        new CalibratingTokenEstimator(policy),
        null,
        null,
        null,
        null,
        null,
        checker);
  }

  /** 044 之前的装配（不注入核验器）。 */
  private PromptBuilder legacyBuilder() {
    return builder(null);
  }

  private static String flatten(PromptBuildResult result) {
    return result.request().content();
  }

  /**
   * 小窗口 + 关摘要的策略：让历史预算远小于三条长结果之和，从而稳定触发「整组跳过」。
   *
   * <p>关摘要（`summaryEnabled=false`）是为了让断言只依赖预算裁剪，而不是摘要生成的路径。
   */
  private static ContextBudgetPolicy tinyWindow() {
    return new ContextBudgetPolicy(
        1024,
        128,
        0.25,
        1.10,
        1.20,
        200,
        0.40,
        400,
        200,
        ContextBudgetPolicy.DEFAULT_REF_CACHE_TTL,
        false,
        0.70,
        4,
        2,
        512,
        java.util.Map.of());
  }

  private static Profile profile() {
    return new Profile(
        "coder",
        "代码助手",
        new Profile.Identity("coder", "你是代码助手。"),
        new Profile.ProviderRef("mock", "small-window", null),
        List.of(TOOL),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(4, 20));
  }

  /** 用真实文件系统读版本：与生产实现同一口径（{@link FilePaths#sha256}）。 */
  private static final class FileSystemChecker implements ReadStalenessChecker {
    @Override
    public CurrentFile currentFile(String realPath) {
      Path path = Path.of(realPath);
      if (!Files.exists(path)) {
        return CurrentFile.deleted();
      }
      try {
        return CurrentFile.present(FilePaths.sha256(path));
      } catch (RuntimeException unreadable) {
        return CurrentFile.unverifiable();
      }
    }
  }

  /** 真实文件系统核验 + 调用计数（证明「同一路径一次组装只读一次盘」）。 */
  private static final class CountingFileSystemChecker implements ReadStalenessChecker {
    private static final FileSystemChecker DELEGATE = new FileSystemChecker();

    private final AtomicInteger calls = new AtomicInteger();

    @Override
    public CurrentFile currentFile(String realPath) {
      calls.incrementAndGet();
      return DELEGATE.currentFile(realPath);
    }
  }

  private static final class EmptyCatalog implements ToolCatalog {
    @Override
    public List<SableTool> toolsFor(Profile profile) {
      return List.of();
    }

    @Override
    public SableTool find(String name) {
      return null;
    }
  }
}
