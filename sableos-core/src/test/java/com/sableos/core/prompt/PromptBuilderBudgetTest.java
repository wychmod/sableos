package com.sableos.core.prompt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.context.ContextLoader;
import com.sableos.core.memory.MemoryProvider;
import com.sableos.core.profile.Profile;
import com.sableos.core.provider.ChatMessage;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionMessage;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolCatalog;
import com.sableos.core.tool.ToolResult;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 019 T011：TC-019-01 长网页与工具配对、TC-019-02 上限边界、整组裁剪与原文不变。 */
class PromptBuilderBudgetTest {

  private static final String CORE_MEM_MARKER = "CORE_MEM_MARKER_019";
  private static final String PAGE_A =
      repeat("PAGE_A_HEAD ", 500) + "PAGE_A_MID_SECRET" + repeat(" PAGE_A_TAIL", 500);
  private static final String PAGE_B =
      repeat("PAGE_B_HEAD ", 500) + "PAGE_B_MID_SECRET" + repeat(" PAGE_B_TAIL", 500);

  private static final ToolCatalog EMPTY_CATALOG = new EmptyCatalog();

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

  private static String repeat(String value, int times) {
    StringBuilder out = new StringBuilder(value.length() * times);
    for (int i = 0; i < times; i++) {
      out.append(value);
    }
    return out.toString();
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

  private PromptBuilder builder(ContextBudgetPolicy policy, ToolResultRefStore refStore) {
    return new PromptBuilder(
        contextLoader,
        new SingleToolCatalog(webFetchTool()),
        (MemoryProvider) profile -> CORE_MEM_MARKER,
        ZoneIdHolder.UTC,
        policy,
        new CalibratingTokenEstimator(policy),
        refStore,
        null,
        null);
  }

  private static SableTool webFetchTool() {
    return new SableTool() {
      @Override
      public String getName() {
        return "web_fetch";
      }

      @Override
      public String getDescription() {
        return "抓取网页并返回正文";
      }

      @Override
      public String getInputSchema() {
        return "{\"type\":\"object\",\"properties\":{\"url\":{\"type\":\"string\"}}}";
      }

      @Override
      public ToolResult execute(com.fasterxml.jackson.databind.JsonNode input) {
        return ToolResult.success("ok");
      }
    };
  }

  private static Session sessionWithTwoLongPages() {
    Session session = new Session("session-019", "daily-agent", "web", "alice");
    session.appendUserMessage("把两份长网页汇总成今日日报");
    session.appendAssistantMessage(
        new com.sableos.core.provider.ProviderResponse(
            null,
            List.of(
                new ToolCallRequest("call-a", "web_fetch", "{\"url\":\"https://a.example\"}"),
                new ToolCallRequest("call-b", "web_fetch", "{\"url\":\"https://b.example\"}")),
            null));
    session.appendToolResult("web_fetch", ToolResult.success(PAGE_A));
    session.appendToolResult("web_fetch", ToolResult.success(PAGE_B));
    return session;
  }

  private static ContextBudgetPolicy smallWindow() {
    return new ContextBudgetPolicy(
        2048,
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

  @Test
  @DisplayName("TC-019-01 长网页被压缩为引用，工具配对与当前任务保留，总量在窗口内，原文不变")
  void longWebPages_preserveToolPairsAndStayWithinWindow() {
    Session session = sessionWithTwoLongPages();
    int sizeBefore = session.messages().size();
    String contentBefore = session.messages().get(2).content();
    InMemoryRefStore refStore = new InMemoryRefStore();
    ContextBudgetPolicy policy = smallWindow();

    PromptBuildResult built = builder(policy, refStore).buildWithBudget(session, profile());

    assertThat(built.breakdown().totalWithReservedOutput())
        .isLessThanOrEqualTo(built.breakdown().modelWindowTokens());
    String content = built.request().content();
    // 系统指令、核心记忆、当前任务都在
    assertThat(content).contains("你是日报助手。", CORE_MEM_MARKER, "User: 把两份长网页汇总成今日日报");
    // 当前轮配对完整：ASSISTANT(web_fetch) + 两条 TOOL 都存在，且顺序一致
    int assistantIndex = content.indexOf("(请求调用工具: web_fetch, web_fetch)");
    int firstRef = content.indexOf("ref_id: ");
    int secondRef = content.indexOf("ref_id: ", firstRef + 1);
    assertThat(assistantIndex).isGreaterThan(0);
    assertThat(firstRef).isGreaterThan(assistantIndex);
    assertThat(secondRef).isGreaterThan(firstRef);
    // 正文中被替换成了受控引用，中段秘密不再进入模型上下文
    assertThat(content).contains("大工具结果已按上下文预算压缩");
    assertThat(content).doesNotContain("PAGE_A_MID_SECRET", "PAGE_B_MID_SECRET");
    // 旧会话缺 toolCallId，整组降级为兼容文本；结构化消息里同样不能泄漏原文
    String structuredAssistantContent =
        built.request().messages().stream()
            .filter(message -> message.role() == ChatMessage.Role.ASSISTANT)
            .map(ChatMessage::content)
            .reduce("", (left, right) -> left + "\n" + right);
    assertThat(structuredAssistantContent)
        .contains("大工具结果已按上下文预算压缩")
        .doesNotContain("PAGE_A_MID_SECRET", "PAGE_B_MID_SECRET");
    // 两次引用均落库且可回查原文
    assertThat(built.toolResultRefs()).hasSize(2);
    assertThat(refStore.list()).hasSize(2);
    for (ToolResultRef ref : built.toolResultRefs()) {
      Optional<ToolResultRefContent> back =
          refStore.readContent("session-019", ref.refId(), 0, 100_000);
      assertThat(back).isPresent();
      assertThat(back.get().content()).contains("MID_SECRET");
      assertThat(back.get().totalChars()).isEqualTo(ref.originalChars());
      assertThat(back.get().effectiveStatus()).isEqualTo(ToolResultRefStatus.AVAILABLE);
    }
    // 原文与历史未被改写
    assertThat(session.messages()).hasSize(sizeBefore);
    assertThat(session.messages().get(2).content()).isEqualTo(contentBefore);
    assertThat(contentBefore).isEqualTo(PAGE_A);
  }

  @Test
  @DisplayName("TC-019-02 必需输入恰好等于窗口上限可发送；超限抛异常且明细点名来源")
  void mandatoryInputBoundary_exactPassesAndOverflowFailsFast() {
    CalibratingTokenEstimator estimator = new CalibratingTokenEstimator(smallWindow());
    Profile profile = profile();
    // 用与实现相同的估算器逐段量出必需段，再扫出「包含 framing 余量后仍恰好可发」的最小窗口；
    // 该窗口 - 1 必然把必需段挤出上限，两个样本分别覆盖 M + R == W 放行与 M + R > W 快速失败。
    int exactWindow = minimalPassingWindow(estimator);
    ContextBudgetPolicy exactPolicy = windowPolicy(exactWindow, 256);

    Session empty = new Session("session-exact", "daily-agent", "web", "alice");
    empty.appendUserMessage("你好");
    PromptBuildResult built =
        new PromptBuilder(
                contextLoader,
                new SingleToolCatalog(webFetchTool()),
                (MemoryProvider) p -> CORE_MEM_MARKER,
                ZoneIdHolder.UTC,
                exactPolicy,
                estimator,
                null,
                null,
                null)
            .buildWithBudget(empty, profile);
    assertThat(built.breakdown().totalWithReservedOutput())
        .isLessThanOrEqualTo(built.breakdown().modelWindowTokens());

    PromptBuilder overflowBuilder =
        new PromptBuilder(
            contextLoader,
            new SingleToolCatalog(webFetchTool()),
            (MemoryProvider) p -> CORE_MEM_MARKER,
            ZoneIdHolder.UTC,
            exactPolicy,
            estimator,
            null,
            null,
            null);
    // 样本 2：同一窗口下把当前任务放大到必需段装不下（FR-004 的常见触发方式）。
    Session second = new Session("session-over", "daily-agent", "web", "alice");
    second.appendUserMessage(repeat("加长任务内容", 500));

    assertThatThrownBy(() -> overflowBuilder.buildWithBudget(second, profile))
        .isInstanceOf(BudgetExceededException.class)
        .satisfies(
            error -> {
              BudgetExceededException exceeded = (BudgetExceededException) error;
              assertThat(exceeded.breakdown().exceeded()).isTrue();
              assertThat(exceeded.breakdown().overflowTokens()).isGreaterThan(0);
              assertThat(exceeded.getMessage()).contains("上下文预算不足", "可调整来源");
              assertThat(exceeded.adjustableSources()).isNotEmpty();
            });
  }

  /** 从保守下界逐步放大窗口，返回第一个不再抛 {@link BudgetExceededException} 的窗口值。 */
  private int minimalPassingWindow(CalibratingTokenEstimator estimator) {
    PromptBuilder probe =
        new PromptBuilder(
            contextLoader,
            new SingleToolCatalog(webFetchTool()),
            (MemoryProvider) p -> CORE_MEM_MARKER,
            ZoneIdHolder.UTC,
            smallWindow(),
            estimator,
            null,
            null,
            null);
    for (int window = 256; window <= 4096; window++) {
      Session session = new Session("probe-" + window, "daily-agent", "web", "alice");
      session.appendUserMessage("你好");
      try {
        probe.buildWithBudget(session, profile(), windowPolicy(window, 256));
      } catch (BudgetExceededException notYet) {
        continue;
      }
      return window;
    }
    throw new AssertionError("在 4096 以内找不到可通过的窗口");
  }

  @Test
  @DisplayName("较早历史按完整单元整组进退：装载时就近优先、不拆配对")
  void earlierHistory_keepsWholeUnitsOnly() {
    Session session = new Session("session-units", "daily-agent", "web", "alice");
    // 早期一对工具组（应被裁掉或整体保留，不能只剩 TOOL）
    session.appendUserMessage("上一次任务");
    session.appendAssistantMessage(
        new com.sableos.core.provider.ProviderResponse(
            null, List.of(new ToolCallRequest("old-1", "web_fetch", "{}")), null));
    session.appendToolResult("web_fetch", ToolResult.success(repeat("旧结果", 400)));
    // 近期一条单消息
    session.appendUserMessage("中间问题");
    // 当前任务
    session.appendUserMessage("当前任务");
    ContextBudgetPolicy policy = smallWindow();
    InMemoryRefStore refStore = new InMemoryRefStore();

    PromptBuildResult built = builder(policy, refStore).buildWithBudget(session, profile());
    String content = built.request().content();

    // 当前任务永远在
    assertThat(content).contains("User: 当前任务");
    // 若旧工具组被保留，ASSISTANT 与其 TOOL 必须同时出现；若被裁，两个都不出现
    boolean hasAssistant = content.contains("(请求调用工具: web_fetch)");
    boolean hasToolResult = content.contains("Tool[web_fetch]");
    assertThat(hasAssistant).isEqualTo(hasToolResult);
    assertThat(built.breakdown().trimmedUnitCount()).isGreaterThanOrEqualTo(0);
  }

  @Test
  @DisplayName("工具估算与实际渲染稳定：两次组装同一会话给出相同预算")
  void repeatedBuild_isDeterministic() {
    Session session = sessionWithTwoLongPages();
    InMemoryRefStore refStore = new InMemoryRefStore();
    PromptBuilder builder = builder(smallWindow(), refStore);

    PromptBuildResult first = builder.buildWithBudget(session, profile());
    PromptBuildResult second = builder.buildWithBudget(session, profile());

    assertThat(second.breakdown().totalEstimatedInputTokens())
        .isEqualTo(first.breakdown().totalEstimatedInputTokens());
    // 幂等复用同一 refId：第二次不会新增引用行
    assertThat(refStore.list()).hasSize(2);
    // 复用已有行时草稿 refId 会被替换：结构化消息也必须对齐最终 refId
    List<String> savedRefIds = second.toolResultRefs().stream().map(ToolResultRef::refId).toList();
    String legacyAssistantContent =
        second.request().messages().stream()
            .filter(message -> message.role() == ChatMessage.Role.ASSISTANT)
            .map(ChatMessage::content)
            .reduce("", (left, right) -> left + "\n" + right);
    assertThat(savedRefIds).allSatisfy(refId -> assertThat(legacyAssistantContent).contains(refId));
  }

  private static ContextBudgetPolicy windowPolicy(int window, int reserve) {
    return new ContextBudgetPolicy(
        window,
        reserve,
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

  /** 固定 UTC，避免测试依赖机器时区。 */
  private static final class ZoneIdHolder {
    private static final java.time.ZoneId UTC = java.time.ZoneOffset.UTC;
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

  private record SingleToolCatalog(SableTool tool) implements ToolCatalog {
    @Override
    public List<SableTool> toolsFor(Profile profile) {
      return List.of(tool);
    }

    @Override
    public SableTool find(String name) {
      return tool.getName().equals(name) ? tool : null;
    }
  }

  /** 纯内存引用存储：验证幂等与回查语义，不依赖数据库。 */
  static final class InMemoryRefStore implements ToolResultRefStore {

    private final List<ToolResultRef> refs = new ArrayList<>();
    private final java.util.Map<String, String> originals = new java.util.HashMap<>();

    List<ToolResultRef> list() {
      return List.copyOf(refs);
    }

    @Override
    public ToolResultRef getOrCreate(CreateToolResultRefCommand command) {
      for (ToolResultRef ref : refs) {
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
              java.time.Instant.now(),
              command.expiresAt());
      refs.add(created);
      originals.put(created.refId(), command.originalContent());
      return created;
    }

    @Override
    public List<ToolResultRef> listBySession(String sessionId) {
      return refs.stream().filter(ref -> ref.sessionId().equals(sessionId)).toList();
    }

    @Override
    public Optional<ToolResultRef> find(String sessionId, String refId) {
      return refs.stream()
          .filter(ref -> ref.sessionId().equals(sessionId) && ref.refId().equals(refId))
          .findFirst();
    }

    @Override
    public Optional<ToolResultRefContent> readContent(
        String sessionId, String refId, int offsetChars, int maxChars) {
      Optional<ToolResultRef> found = find(sessionId, refId);
      if (found.isEmpty()) {
        return Optional.empty();
      }
      String original = originals.get(refId);
      int offset = Math.max(0, offsetChars);
      int end = Math.min(original.length(), offset + Math.max(1, maxChars));
      return Optional.of(
          new ToolResultRefContent(
              found.get(),
              ToolResultRefStatus.AVAILABLE,
              original.substring(offset, end),
              offset,
              end - offset,
              original.length(),
              end < original.length(),
              null));
    }

    @Override
    public int markCacheExpiredByArtifactId(String artifactId) {
      return 0;
    }
  }

  @Test
  @DisplayName("Minor 5：受控片段永不比原文更长，替换后上下文不会变大")
  void snippetNeverLongerThanOriginal() {
    String original = repeat("短内容", 100);
    ToolResultRef draft = draftFor("session-short", original);
    String snippet = ToolResultRefSnippetFormatter.format(draft, original, 400, 200);
    String compact = ToolResultRefSnippetFormatter.compact(draft);

    assertThat(snippet.length()).isLessThanOrEqualTo(original.length());
    assertThat(compact.length()).isLessThanOrEqualTo(original.length());

    // 渲染路径：任何一个进入上下文的大结果，替换后的文本都不比原文长
    Session session = new Session("session-short", "daily-agent", "web", "alice");
    session.appendUserMessage("查一下");
    session.appendAssistantMessage(
        new com.sableos.core.provider.ProviderResponse(
            null, List.of(new ToolCallRequest("c1", "web_fetch", "{}")), null));
    session.appendToolResult("web_fetch", ToolResult.success(original));

    PromptBuildResult built =
        builder(smallWindow(), new InMemoryRefStore()).buildWithBudget(session, profile());

    // 任何进入上下文的引用，其片段都不比原文长（必要时退化为紧凑引用头）
    for (ToolResultRef ref : built.toolResultRefs()) {
      assertThat(ref.snippetText().length()).isLessThanOrEqualTo(ref.originalChars());
    }
  }

  private static ToolResultRef draftFor(String sessionId, String content) {
    return new ToolResultRef(
        ToolResultRefIds.newRefId(),
        sessionId,
        null,
        null,
        null,
        2,
        "web_fetch",
        content.length(),
        0,
        "",
        "sha",
        "INLINE_CACHE",
        null,
        ToolResultRefStatus.AVAILABLE,
        java.time.Instant.now(),
        java.time.Instant.now().plusSeconds(3600));
  }

  @Test
  @DisplayName("Minor 6：渲染越限的提示按实际总输入构成输出，数字自洽")
  void overflowMessage_reportsActualComposition() {
    BudgetBreakdown rendered =
        new BudgetBreakdown(
            "mock",
            "small",
            false,
            false,
            2048,
            512,
            1536,
            100,
            100,
            100,
            158,
            24,
            0,
            1580,
            1904,
            0,
            0,
            true,
            368,
            List.of("currentTask"));
    String message = rendered.describeOverflow();
    assertThat(message).contains("总输入", "1904", "512", "2048", "超出 368");
    assertThat(message).doesNotContain("必需输入(482)");
  }

  @Test
  @DisplayName("Minor 8：被裁掉的历史单元不登记引用、不计入引用统计")
  void trimmedHistoryLeavesNoOrphanRefs() {
    Session session = new Session("session-orphan", "daily-agent", "web", "alice");
    // 早期一段大文本单元（非工具结果，无法压缩）：预算内整组放不下，应被跳过
    session.appendUserMessage(repeat("早期无关内容", 2000));
    session.appendUserMessage("中间问题");
    session.appendUserMessage("当前任务");
    InMemoryRefStore refStore = new InMemoryRefStore();

    PromptBuildResult built = builder(smallWindow(), refStore).buildWithBudget(session, profile());

    assertThat(built.request().content()).doesNotContain("早期无关内容");
    assertThat(refStore.list()).isEmpty();
    assertThat(built.breakdown().referencedToolResultCount()).isZero();
  }

  @Test
  @DisplayName("Minor 9：遇到装不下的单元整组跳过并继续尝试更早的单元")
  void selectHistory_skipsUnfitUnitAndKeepsEarlierOne() {
    Session session = new Session("session-skip", "daily-agent", "web", "alice");
    // 最早：一小段可装下的历史
    session.appendUserMessage("很早的小问题");
    // 中间：一个超大工具组，装不下
    session.appendUserMessage("中间大任务");
    session.appendAssistantMessage(
        new com.sableos.core.provider.ProviderResponse(
            null, List.of(new ToolCallRequest("big-1", "web_fetch", "{}")), null));
    session.appendToolResult("web_fetch", ToolResult.success(repeat("大结果", 2000)));
    // 当前任务
    session.appendUserMessage("当前任务");
    InMemoryRefStore refStore = new InMemoryRefStore();

    PromptBuildResult built = builder(smallWindow(), refStore).buildWithBudget(session, profile());
    String content = built.request().content();

    assertThat(content).contains("User: 当前任务");
    // 大组被整组跳过，但更早的小问句仍被装入（continue 而非 break）
    assertThat(content).contains("User: 很早的小问题");
    assertThat(content).doesNotContain("Tool[web_fetch]: Tool[web_fetch]");
  }

  @Test
  @DisplayName("Major 3：当前轮多个大结果按剩余预算累计扣减，不会相加越限")
  void currentTurnToolResults_shareRemainingBudget() {
    Session session = sessionWithThreeLongPages();
    InMemoryRefStore refStore = new InMemoryRefStore();

    PromptBuildResult built = builder(smallWindow(), refStore).buildWithBudget(session, profile());

    assertThat(built.breakdown().totalWithReservedOutput())
        .isLessThanOrEqualTo(built.breakdown().modelWindowTokens());
    // 三个大结果都被压缩为各自的引用
    assertThat(built.toolResultRefs()).hasSize(3);
  }

  @Test
  @DisplayName("Major 4：校准分母计入工具 schema，工具越多不会系统性抬高系数")
  void calibrationDenominator_includesToolSchemas() {
    CalibratingTokenEstimator estimator = new CalibratingTokenEstimator(smallWindow());
    String text = "正文";
    int withoutTools = estimator.estimateRawPromptTokens(text, List.of());
    int withTools = estimator.estimateRawPromptTokens(text, List.of(webFetchTool()));

    assertThat(withTools).isGreaterThan(withoutTools);
    // 分子与分母同口径：用含工具的分母校准，系数不会因为工具 schema 被放大。
    estimator.recordActualUsage("mock", "small-window", withTools, withTools + 10);
    assertThat(estimator.factorOf("mock", "small-window")).isLessThan(1.6);
  }

  private static Session sessionWithThreeLongPages() {
    Session session = new Session("session-three", "daily-agent", "web", "alice");
    session.appendUserMessage("把三份长网页汇总成今日日报");
    session.appendAssistantMessage(
        new com.sableos.core.provider.ProviderResponse(
            null,
            List.of(
                new ToolCallRequest("call-a", "web_fetch", "{}"),
                new ToolCallRequest("call-b", "web_fetch", "{}"),
                new ToolCallRequest("call-c", "web_fetch", "{}")),
            null));
    session.appendToolResult("web_fetch", ToolResult.success(PAGE_A));
    session.appendToolResult("web_fetch", ToolResult.success(PAGE_B));
    session.appendToolResult(
        "web_fetch",
        ToolResult.success(
            repeat("PAGE_C_HEAD ", 600) + "PAGE_C_MID_SECRET" + repeat(" PAGE_C_TAIL", 600)));
    return session;
  }

  /** 测试辅助：构造一条带工具调用的历史消息。 */
  @SuppressWarnings("unused")
  private static SessionMessage assistantWithCalls(ToolCallRequest... calls) {
    return new SessionMessage(
        com.sableos.core.session.MessageRole.ASSISTANT, null, List.of(calls), null, null);
  }
}
