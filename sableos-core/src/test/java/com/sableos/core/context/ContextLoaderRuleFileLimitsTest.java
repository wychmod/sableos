package com.sableos.core.context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.sableos.core.profile.Profile;
import com.sableos.core.prompt.PromptBuilder;
import com.sableos.core.provider.ProviderService;
import com.sableos.core.react.ReActLoop;
import com.sableos.core.session.Session;
import com.sableos.core.tool.ToolCatalog;
import com.sableos.core.tool.ToolExecutor;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * 046 验收：系统消息规则文件的单文件字节上限（US1）与工作区级 bootstrap 默认清单（US2）。
 *
 * <p>上限按<b>字节</b>计——中文在 UTF-8 下一个字占 3 字节，用中文内容才能证明判定口径不是字符数。
 *
 * <p>US1 的核心断言是「超限即停止、绝不发半份规则」：除了异常消息带相对路径与上限，还断言装配层在超限时 一次模型调用都没发生（{@code ProviderService} 零交互）。
 */
class ContextLoaderRuleFileLimitsTest {

  private static final int LIMIT = 64;

  @TempDir Path agentsDir;

  @TempDir Path bootstrapDir;

  @TempDir Path skillsRoot;

  private ContextLoader loader(int maxRuleFileBytes) {
    return new ContextLoader(agentsDir, bootstrapDir, skillsRoot, List.of(), maxRuleFileBytes);
  }

  private ContextLoader loader(List<String> defaults) {
    return new ContextLoader(agentsDir, bootstrapDir, skillsRoot, defaults, 1 << 20);
  }

  private static Profile profile(String name, List<String> bootstrap) {
    return new Profile(
        name,
        "测试 Agent",
        new Profile.Identity(name, "你是测试 Agent。"),
        new Profile.ProviderRef("mock", "model", null),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        bootstrap,
        new Profile.Settings(null, null));
  }

  private Path writeAgent(String name, String markdown) throws IOException {
    Path dir = agentsDir.resolve(name);
    Files.createDirectories(dir);
    Path file = dir.resolve("AGENT.md");
    Files.writeString(file, markdown, StandardCharsets.UTF_8);
    return file;
  }

  /** 测试内容：全部是中文（UTF-8 每字 3 字节），用于证明上限按字节而非字符计。 */
  private static String chinese(int chars) {
    return "规".repeat(chars);
  }

  // ---------------------------------------------------------------- US1：单文件字节上限

  @Test
  @DisplayName("US1 普通文件：限内完整加载，中文按字节正确解码")
  void normalFile_loadsCompletely() throws IOException {
    writeAgent("ops", "你是运维助手。");
    Files.writeString(bootstrapDir.resolve("base.md"), chinese(10), StandardCharsets.UTF_8);

    // 10 个中文 = 30 字节 < 64
    String prompt = loader(LIMIT).systemPrompt(profile("ops", List.of("base.md")));
    assertThat(prompt).contains(chinese(10));
  }

  @Test
  @DisplayName("US1 恰好达到上限：按字节计恰好等于上限仍可发送，规则完整")
  void exactlyAtLimit_loadsCompletely() throws IOException {
    // 64 字节上限下取 21 个中文 = 63 字节，再补 1 个 ASCII 恰好 64 字节
    String content = chinese(21) + "x";
    assertThat(content.getBytes(StandardCharsets.UTF_8)).hasSize(LIMIT);
    Files.writeString(bootstrapDir.resolve("base.md"), content, StandardCharsets.UTF_8);

    String prompt = loader(LIMIT).systemPrompt(profile("ops", List.of("base.md")));
    assertThat(prompt).contains(content);
  }

  @Test
  @DisplayName("US1 恰好差一个字节越限：22 个中文 = 66 字节 > 64，必须失败而不是截断")
  void oneByteOverLimit_failsFast() throws IOException {
    String content = chinese(22);
    assertThat(content.getBytes(StandardCharsets.UTF_8)).hasSize(66);
    Files.writeString(bootstrapDir.resolve("base.md"), content, StandardCharsets.UTF_8);

    ContextLoader loader = loader(LIMIT);
    Profile profile = profile("ops", List.of("base.md"));
    assertThatThrownBy(() -> loader.systemPrompt(profile))
        .isInstanceOf(ContextRuleFileTooLargeException.class)
        .hasMessageContaining("base.md")
        .hasMessageContaining(String.valueOf(LIMIT) + " bytes")
        .hasMessageContaining("未向模型发送不完整规则");
  }

  @Test
  @DisplayName("US1 超限的 AGENT.md 正文：按生产布局相对工作区根点名到 agents/<name>/AGENT.md")
  void oversizedAgentBody_reportsRelativePath() throws IOException {
    // 生产布局：bootstrapDir 即工作区根，agentsDir = <root>/agents
    Path workspaceRoot = bootstrapDir;
    Path agentDir = workspaceRoot.resolve("agents").resolve("ops");
    Files.createDirectories(agentDir);
    Files.writeString(agentDir.resolve("AGENT.md"), chinese(30), StandardCharsets.UTF_8);
    ContextLoader loader =
        new ContextLoader(
            workspaceRoot.resolve("agents"),
            workspaceRoot,
            workspaceRoot.resolve("skills"),
            List.of(),
            LIMIT);

    Profile profile = profile("ops", List.of());
    assertThatThrownBy(() -> loader.systemPrompt(profile))
        .isInstanceOf(ContextRuleFileTooLargeException.class)
        .hasMessageContaining("agents/ops/AGENT.md")
        .hasMessageContaining(String.valueOf(LIMIT) + " bytes");
  }

  @Test
  @DisplayName("US1 超限异常携带结构化字段（相对路径 + 上限），供诊断与映射复用")
  void oversizedException_carriesStructuredFields() throws IOException {
    Files.writeString(bootstrapDir.resolve("big.md"), chinese(30), StandardCharsets.UTF_8);

    ContextLoader loader = loader(LIMIT);
    Profile profile = profile("ops", List.of("big.md"));
    assertThatThrownBy(() -> loader.systemPrompt(profile))
        .isInstanceOfSatisfying(
            ContextRuleFileTooLargeException.class,
            ex -> {
              assertThat(ex.relativePath()).isEqualTo("big.md");
              assertThat(ex.maxFileBytes()).isEqualTo(LIMIT);
            });
  }

  @Test
  @DisplayName("US1 上限非正：装配期快速失败，不静默回落")
  void nonPositiveLimit_failsAtConstruction() {
    assertThatThrownBy(() -> new ContextLoader(agentsDir, bootstrapDir, skillsRoot, List.of(), 0))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("max-file-bytes");
    assertThatThrownBy(() -> new ContextLoader(agentsDir, bootstrapDir, skillsRoot, List.of(), -1))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("max-file-bytes");
  }

  @Test
  @DisplayName("US1 缺省构造器取 1 MiB 上限（既有装配行为不变）")
  void defaultConstructor_usesDefaultLimit() throws IOException {
    writeAgent("ops", "正文。");
    ContextLoader loader = new ContextLoader(agentsDir, bootstrapDir, skillsRoot);
    assertThat(loader.maxRuleFileBytes()).isEqualTo(ContextLoader.DEFAULT_MAX_RULE_FILE_BYTES);
    assertThat(loader.systemPrompt(profile("ops", List.of()))).contains("正文。");
  }

  @Test
  @DisplayName("US1 超限时运行零模型调用：ReActLoop 在组装阶段就抛错")
  void oversizedFile_neverCallsProvider() throws IOException {
    writeAgent("ops", chinese(30));
    PromptBuilder builder = new PromptBuilder(loader(LIMIT), emptyCatalog(), null);
    ProviderService provider = mock(ProviderService.class);
    ReActLoop loop = new ReActLoop(provider, builder, mock(ToolExecutor.class));

    Session session = new Session("s-1", "ops", "cli", "u-1");
    assertThatThrownBy(() -> loop.runWithReason(session, "你好", profile("ops", List.of())))
        .isInstanceOf(ContextRuleFileTooLargeException.class);
    // 组装阶段失败 → 一次模型调用都没有发生
    verifyNoInteractions(provider);
  }

  // ---------------------------------------------------------------- US2：工作区级默认清单

  @Test
  @DisplayName("US2 默认清单为空：输出与显式传空清单逐字节一致（回归）")
  void emptyDefaults_behavesLikeBefore() throws IOException {
    writeAgent("ops", "你是运维助手。");
    Files.writeString(bootstrapDir.resolve("own.md"), "自有启动规则。", StandardCharsets.UTF_8);
    Profile profile = profile("ops", List.of("own.md"));

    String noDefaults = loader(List.of()).systemPrompt(profile);
    String legacy = new ContextLoader(agentsDir, bootstrapDir, skillsRoot).systemPrompt(profile);

    assertThat(noDefaults).isEqualTo(legacy).contains("自有启动规则。");
  }

  @Test
  @DisplayName("US2 默认清单 + Agent 清单：先默认后 Agent，顺序稳定")
  void defaultsThenAgentOrder_isPreserved() throws IOException {
    writeAgent("ops", "正文。");
    Files.writeString(bootstrapDir.resolve("workspace.md"), "工作区共享规则。", StandardCharsets.UTF_8);
    Files.writeString(bootstrapDir.resolve("own.md"), "Agent 专用规则。", StandardCharsets.UTF_8);

    String prompt = loader(List.of("workspace.md")).systemPrompt(profile("ops", List.of("own.md")));

    assertThat(prompt.indexOf("工作区共享规则。")).isLessThan(prompt.indexOf("Agent 专用规则。"));
    assertThat(prompt).contains("工作区共享规则。").contains("Agent 专用规则。");
  }

  @Test
  @DisplayName("US2 重复引用同一文件：只加载一份（默认与 Agent 都写 AGENTS.md）")
  void duplicateReference_loadsOnce() throws IOException {
    writeAgent("ops", "正文。");
    Files.writeString(bootstrapDir.resolve("AGENTS.md"), "共享约定正文。", StandardCharsets.UTF_8);

    String prompt =
        loader(List.of("AGENTS.md")).systemPrompt(profile("ops", List.of("./AGENTS.md")));

    assertThat(countOccurrences(prompt, "共享约定正文。")).isEqualTo(1);
  }

  @Test
  @DisplayName("US2 规范化后同一路径视为同一文件（AGENTS.md 与 ./AGENTS.md）")
  void normalizedPathDeduplicates() throws IOException {
    writeAgent("ops", "正文。");
    Files.writeString(bootstrapDir.resolve("AGENTS.md"), "共享约定正文。", StandardCharsets.UTF_8);

    String prompt =
        loader(List.of("./AGENTS.md", "AGENTS.md"))
            .systemPrompt(profile("ops", List.of("AGENTS.md")));

    assertThat(countOccurrences(prompt, "共享约定正文。")).isEqualTo(1);
  }

  @Test
  @DisplayName("US2 新建 Agent 同样自动带上默认清单（装配层按 Profile 组装，不区分新旧）")
  void laterCreatedAgent_alsoGetsDefaults() throws IOException {
    ContextLoader loader = loader(List.of("AGENTS.md"));
    Files.writeString(bootstrapDir.resolve("AGENTS.md"), "共享约定正文。", StandardCharsets.UTF_8);

    writeAgent("existing-agent", "已有 Agent 正文。");
    writeAgent("brand-new-agent", "新建 Agent 正文。");

    assertThat(loader.systemPrompt(profile("existing-agent", List.of()))).contains("共享约定正文。");
    assertThat(loader.systemPrompt(profile("brand-new-agent", List.of()))).contains("共享约定正文。");
  }

  @Test
  @DisplayName("US2 带专用启动文件的 Agent：默认清单与专用文件都加载")
  void agentWithOwnBootstrap_loadsBoth() throws IOException {
    writeAgent("ops", "正文。");
    Files.writeString(bootstrapDir.resolve("AGENTS.md"), "共享约定正文。", StandardCharsets.UTF_8);
    Files.writeString(bootstrapDir.resolve("ops-extra.md"), "运维专用启动文件。", StandardCharsets.UTF_8);

    String prompt =
        loader(List.of("AGENTS.md")).systemPrompt(profile("ops", List.of("ops-extra.md")));

    assertThat(prompt).contains("共享约定正文。").contains("运维专用启动文件。");
  }

  @Test
  @DisplayName("US2 默认清单里的缺失文件仍按既有语义 WARN 跳过，不阻断组装")
  void missingDefaultFile_isSkipped() throws IOException {
    writeAgent("ops", "正文。");
    Files.writeString(bootstrapDir.resolve("AGENTS.md"), "共享约定正文。", StandardCharsets.UTF_8);

    String prompt =
        loader(List.of("NO_SUCH.md", "AGENTS.md")).systemPrompt(profile("ops", List.of()));

    assertThat(prompt).contains("共享约定正文。").doesNotContain("NO_SUCH");
  }

  @Test
  @DisplayName("US2 默认清单中的文件同样受单文件上限约束")
  void defaultFile_isSubjectToLimit() throws IOException {
    writeAgent("ops", "正文。");
    Files.writeString(bootstrapDir.resolve("AGENTS.md"), chinese(30), StandardCharsets.UTF_8);
    ContextLoader loader =
        new ContextLoader(agentsDir, bootstrapDir, skillsRoot, List.of("AGENTS.md"), LIMIT);

    Profile profile = profile("ops", List.of());
    assertThatThrownBy(() -> loader.systemPrompt(profile))
        .isInstanceOf(ContextRuleFileTooLargeException.class)
        .hasMessageContaining("AGENTS.md");
  }

  @ParameterizedTest
  @ValueSource(strings = {"AGENTS.md", "./AGENTS.md"})
  @DisplayName("US2 单个 AGENTS.md 只配置一次，两种书写都只注入一份")
  void singleAgentsFileInjectedOnce(String entry) throws IOException {
    writeAgent("ops", "正文。");
    Files.writeString(bootstrapDir.resolve("AGENTS.md"), "共享约定正文。", StandardCharsets.UTF_8);

    String prompt =
        loader(List.of(entry)).systemPrompt(profile("ops", List.of("AGENTS.md", "AGENTS.md")));

    assertThat(countOccurrences(prompt, "共享约定正文。")).isEqualTo(1);
  }

  private static int countOccurrences(String text, String needle) {
    int count = 0;
    int index = text.indexOf(needle);
    while (index >= 0) {
      count++;
      index = text.indexOf(needle, index + needle.length());
    }
    return count;
  }

  private static ToolCatalog emptyCatalog() {
    return new ToolCatalog() {
      @Override
      public List<com.sableos.core.tool.SableTool> toolsFor(Profile profile) {
        return List.of();
      }

      @Override
      public com.sableos.core.tool.SableTool find(String name) {
        return null;
      }
    };
  }
}
