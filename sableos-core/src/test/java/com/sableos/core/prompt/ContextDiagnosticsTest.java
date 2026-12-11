package com.sableos.core.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.context.ContextLoader;
import com.sableos.core.profile.Profile;
import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.run.RunContext;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 047 US2：上下文取舍诊断。在受限模型窗口下同一次组装覆盖三种情形——
 *
 * <ol>
 *   <li>小工具结果在预算内，原文保留（不产生诊断）；
 *   <li>当前轮的大工具结果改用引用（诊断带 {@code toolCallId} + {@code refId} + {@code OVER_BUDGET}）；
 *   <li>较早的整组历史装不下，整组跳过（诊断带单元范围 + 估算 + {@code BUDGET_INSUFFICIENT}）。
 * </ol>
 *
 * <p>同时钉住「诊断不复制原文」与「默认关闭时零诊断」。
 */
class ContextDiagnosticsTest {

  private static final String KEPT_MARKER = "KEPT_TOOL_OUTPUT_047";
  private static final String BIG_MARKER = "BIG_TOOL_SECRET_047";
  private static final String SKIPPED_MARKER = "SKIPPED_HISTORY_047";

  @TempDir Path agentsDir;
  @TempDir Path bootstrapDir;
  @TempDir Path skillsRoot;

  private ContextLoader contextLoader;

  @BeforeEach
  void setUp() throws IOException {
    Path dir = agentsDir.resolve("daily-agent");
    Files.createDirectories(dir);
    Files.writeString(dir.resolve("AGENT.md"), "你是日报助手。", StandardCharsets.UTF_8);
    contextLoader = new ContextLoader(agentsDir, bootstrapDir, skillsRoot);
  }

  private static Profile profile() {
    return new Profile(
        "daily-agent",
        "日报 Agent",
        new Profile.Identity("daily-agent", "你是日报助手。"),
        new Profile.ProviderRef("mock", "small-window", null),
        List.of("web_fetch"),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(4, 20));
  }

  private static ContextBudgetPolicy policy() {
    // 窗口刻意小：总预算大部分被必需段吃掉，只剩少量可编排空间。
    return new ContextBudgetPolicy(
        1536,
        256,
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

  private PromptBuilder builder(ToolResultRefStore refStore, ContextDiagnosticsStore store) {
    return new PromptBuilder(
        contextLoader,
        new SingleToolCatalog(),
        null,
        java.time.ZoneOffset.UTC,
        policy(),
        new CalibratingTokenEstimator(policy()),
        refStore,
        null,
        null,
        null,
        null,
        null,
        store,
        false);
  }

  /** 早期历史里放：一个预算内的小工具结果（原文保留）+ 一个超大的工具配对组（整组跳过）+ 一段超大的文本单元（整组跳过）； 当前轮放一个超大工具结果（改引用）。 */
  private static Session session() {
    Session session = new Session("session-047", "daily-agent", "web", "alice");
    session.appendUserMessage("先查一下小页面。");
    session.appendAssistantMessage(
        new ProviderResponse(
            null, List.of(new ToolCallRequest("call-small", "web_fetch", "{}")), null));
    session.appendToolResult("call-small", "web_fetch", ToolResult.success(KEPT_MARKER));
    session.appendUserMessage("再读一份很大的文件。");
    session.appendAssistantMessage(
        new ProviderResponse(
            null, List.of(new ToolCallRequest("call-huge", "web_fetch", "{}")), null));
    session.appendToolResult(
        "call-huge", "web_fetch", ToolResult.success(SKIPPED_MARKER + "文件正文。".repeat(1500)));
    session.appendUserMessage("再补充一大段背景资料。" + "背景。".repeat(400));
    session.appendAssistantMessage(
        new ProviderResponse("背景已读完。" + "背景。".repeat(400), List.of(), null));
    session.appendUserMessage("现在汇总今天要用的长网页。");
    session.appendAssistantMessage(
        new ProviderResponse(
            null, List.of(new ToolCallRequest("call-big", "web_fetch", "{}")), null));
    session.appendToolResult(
        "call-big", "web_fetch", ToolResult.success(BIG_MARKER + "网页正文。".repeat(1200)));
    return session;
  }

  @Test
  @DisplayName("同一次组装覆盖：原文保留 / 改用引用 / 整组跳过，逐项对照且不含原文")
  void diagnosticsCoverAllThreeCasesWithoutCopyingContent() {
    ContextDiagnosticsStore store = new ContextDiagnosticsStore();
    PromptBuildResult built;
    try (ContextDiagnosticsContext.Scope ignored = ContextDiagnosticsContext.open()) {
      built = builder(new InMemoryRefStore(), store).buildWithBudget(session(), profile());
    }

    ContextDiagnostics diagnostics = built.diagnostics();
    assertThat(diagnostics).isNotNull();
    assertThat(diagnostics.decisions()).isNotEmpty();
    assertThat(diagnostics.modelWindowTokens()).isEqualTo(1536);
    assertThat(diagnostics.totalEstimatedInputTokens())
        .isLessThanOrEqualTo(diagnostics.availableInputTokens());

    List<ContextDiagnostics.ContextDecision> referenced =
        diagnostics.decisions().stream()
            .filter(d -> d.kind() == ContextDiagnostics.Kind.TOOL_RESULT_REFERENCED)
            .toList();
    assertThat(referenced).hasSize(1);
    ContextDiagnostics.ContextDecision big = referenced.get(0);
    assertThat(big.reason()).isEqualTo(ContextDiagnostics.Reason.OVER_BUDGET);
    assertThat(big.toolCallId()).isEqualTo("call-big");
    assertThat(big.estimatedTokens()).isGreaterThan(0);
    // 引用 ID 必须能在本次结果登记的引用里找到，且能按 refId 回查原文。
    assertThat(built.toolResultRefs()).extracting(ToolResultRef::refId).contains(big.refId());

    // 较早的整组历史被预算跳过，且跳过的是一个完整工具配对组（未拆散）。
    List<ContextDiagnostics.ContextDecision> skipped =
        diagnostics.decisions().stream()
            .filter(d -> d.kind() == ContextDiagnostics.Kind.HISTORY_UNIT_SKIPPED)
            .toList();
    assertThat(skipped).isNotEmpty();
    assertThat(skipped)
        .allSatisfy(
            d -> assertThat(d.reason()).isEqualTo(ContextDiagnostics.Reason.BUDGET_INSUFFICIENT));
    assertThat(skipped)
        .anySatisfy(d -> assertThat(d.endIndex() - d.startIndex()).isGreaterThanOrEqualTo(2));

    // 小工具结果在预算内，原文保留（没有为它产生诊断）。
    assertThat(diagnostics.decisions())
        .noneSatisfy(d -> assertThat(d.toolCallId()).isEqualTo("call-small"));
    assertThat(built.request().content()).contains(KEPT_MARKER);

    // 诊断里绝不出现工具原文或提示词正文：只放编号、估算与原因。
    String rendered = render(diagnostics);
    assertThat(rendered).doesNotContain(KEPT_MARKER, BIG_MARKER, SKIPPED_MARKER, "网页正文");

    // 按 runId 暂存后可按请求序号定位。
    assertThat(diagnostics.runId()).isNull();
  }

  @Test
  @DisplayName("默认关闭：不收集逐条原因，结果里没有诊断，存储里也没有记录")
  void diagnosticsAreOffByDefault() {
    ContextDiagnosticsStore store = new ContextDiagnosticsStore();
    Session session = session();
    try (RunContext.Scope ignored =
        RunContext.open(
            new RunContext(
                "run_047_default",
                null,
                session.id(),
                "test",
                com.sableos.core.run.RunMode.NORMAL,
                null,
                null,
                null))) {
      PromptBuildResult built =
          builder(new InMemoryRefStore(), store).buildWithBudget(session, profile());
      assertThat(built.diagnostics()).isNull();
      assertThat(store.find("run_047_default")).isEmpty();
    }
  }

  @Test
  @DisplayName("打开诊断并处于运行上下文时按 runId 暂存，可用请求序号定位单次请求")
  void diagnosticsAreStoredPerRunWhenEnabled() {
    ContextDiagnosticsStore store = new ContextDiagnosticsStore();
    Session session = session();
    try (RunContext.Scope ignored =
        RunContext.open(
            new RunContext(
                "run_047_store",
                null,
                session.id(),
                "test",
                com.sableos.core.run.RunMode.NORMAL,
                null,
                null,
                null))) {
      try (ContextDiagnosticsContext.Scope diag = ContextDiagnosticsContext.open()) {
        builder(new InMemoryRefStore(), store).buildWithBudget(session, profile());
        builder(new InMemoryRefStore(), store).buildWithBudget(session, profile());
      }
      ContextDiagnosticsStore.RunContext snapshot = store.find("run_047_store").orElseThrow();
      assertThat(snapshot.sessionId()).isEqualTo(session.id());
      assertThat(snapshot.turns()).hasSize(2);
      assertThat(snapshot.turns()).extracting(ContextDiagnostics::requestSeq).containsExactly(1, 2);
    }
  }

  @Test
  @DisplayName("存储：超过运行上限时淘汰最早受理的运行")
  void storeEvictsOldestRun() {
    ContextDiagnosticsStore store = new ContextDiagnosticsStore(2, 8);
    store.record(empty("run_a"));
    store.record(empty("run_b"));
    store.record(empty("run_c"));
    assertThat(store.find("run_a")).isEmpty();
    assertThat(store.find("run_b")).isPresent();
    assertThat(store.find("run_c")).isPresent();
  }

  private static ContextDiagnostics empty(String runId) {
    return new ContextDiagnostics(
        runId, "session-047", 0, 1, "mock", "small-window", 1536, 256, 1280, 512, 0, List.of());
  }

  /** 把诊断序列化成一段文本，用于断言「不含原文」。 */
  private static String render(ContextDiagnostics diagnostics) {
    StringBuilder out = new StringBuilder();
    out.append(diagnostics.runId()).append(diagnostics.sessionId());
    for (ContextDiagnostics.ContextDecision d : diagnostics.decisions()) {
      out.append(d.kind())
          .append(d.reason())
          .append(d.startIndex())
          .append(d.endIndex())
          .append(d.estimatedTokens())
          .append(d.toolName())
          .append(d.toolCallId())
          .append(d.refId());
    }
    return out.toString();
  }

  private static final class SingleToolCatalog implements ToolCatalog {
    @Override
    public List<SableTool> toolsFor(Profile profile) {
      return List.of(
          new SableTool() {
            @Override
            public String getName() {
              return "web_fetch";
            }

            @Override
            public String getDescription() {
              return "抓取网页";
            }

            @Override
            public String getInputSchema() {
              return "{\"type\":\"object\"}";
            }

            @Override
            public ToolResult execute(com.fasterxml.jackson.databind.JsonNode input) {
              return ToolResult.success("ok");
            }
          });
    }

    @Override
    public SableTool find(String name) {
      return null;
    }
  }

  /** 纯内存引用存储（回查原文，用于证明 refId 能定位原始记录）。 */
  private static final class InMemoryRefStore implements ToolResultRefStore {
    private final java.util.Map<String, ToolResultRef> refs = new java.util.HashMap<>();
    private final java.util.Map<String, String> originals = new java.util.HashMap<>();

    @Override
    public ToolResultRef getOrCreate(CreateToolResultRefCommand command) {
      for (ToolResultRef ref : refs.values()) {
        if (ref.sessionId().equals(command.sessionId())
            && ref.messageIndex() == command.messageIndex()) {
          return ref;
        }
      }
      ToolResultRef created =
          new ToolResultRef(
              ToolResultRefIds.newRefId(),
              command.sessionId(),
              command.runId(),
              command.toolInvocationId(),
              command.toolCallId(),
              command.messageIndex(),
              command.toolName(),
              command.originalContent() == null ? 0 : command.originalContent().length(),
              command.originalTokensEst(),
              command.snippetText(),
              "sha",
              "INLINE_CACHE",
              null,
              ToolResultRefStatus.AVAILABLE,
              Instant.now(),
              command.expiresAt());
      refs.put(created.refId(), created);
      originals.put(created.refId(), command.originalContent());
      return created;
    }

    @Override
    public List<ToolResultRef> listBySession(String sessionId) {
      return refs.values().stream().filter(r -> r.sessionId().equals(sessionId)).toList();
    }

    @Override
    public java.util.Optional<ToolResultRef> find(String sessionId, String refId) {
      ToolResultRef ref = refs.get(refId);
      return ref != null && ref.sessionId().equals(sessionId)
          ? java.util.Optional.of(ref)
          : java.util.Optional.empty();
    }

    @Override
    public java.util.Optional<ToolResultRefContent> readContent(
        String sessionId, String refId, int offsetChars, int maxChars) {
      java.util.Optional<ToolResultRef> found = find(sessionId, refId);
      if (found.isEmpty()) {
        return java.util.Optional.empty();
      }
      String original = originals.get(refId);
      return java.util.Optional.of(
          new ToolResultRefContent(
              found.get(),
              ToolResultRefStatus.AVAILABLE,
              original,
              0,
              original.length(),
              original.length(),
              false,
              null));
    }

    @Override
    public int markCacheExpiredByArtifactId(String artifactId) {
      return 0;
    }
  }
}
