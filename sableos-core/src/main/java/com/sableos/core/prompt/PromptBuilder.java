package com.sableos.core.prompt;

import com.sableos.core.context.ContextLoader;
import com.sableos.core.memory.MemoryProvider;
import com.sableos.core.memory.MemoryRecallQuery;
import com.sableos.core.profile.Profile;
import com.sableos.core.provider.ChatMessage;
import com.sableos.core.provider.ProviderRequest;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.run.RunContext;
import com.sableos.core.session.MessageRole;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionMessage;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolCatalog;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 本轮上下文的组装器：系统指令（末尾附当前时间）→ 核心记忆（无则跳过）→ 会话摘要（有则插入）→ 历史 → 当前任务边界 → 工具列表。
 *
 * <p>两类组装路径并存：
 *
 * <ul>
 *   <li>{@link #build(Session, Profile)}：17 节起沿用的固定条数（{@code maxHistoryTurns}）截断，保持既有单测与装配零改动。
 *   <li>{@link #buildWithBudget(Session, Profile)}：019 起的主路径，以模型窗口为上限分配预算（FR-001）。必需段（系统指令 / 核心记忆 /
 *       工具定义 / 当前用户任务 / 结构余量）与预留输出先被扣除，剩余预算内先装当前轮工具配对、再装有效的会话摘要、最后按 {@link HistoryUnit}
 *       从新到旧装近期历史；超单结果预算的工具结果替换为受控片段 + 引用（FR-003），原始 {@code Session} 内容前后不变。
 * </ul>
 *
 * <p><b>失败语义</b>：必需段加预留输出超过窗口时抛 {@link BudgetExceededException}，由上层在调用 Provider 之前快速失败（FR-004，
 * TC-019-02 断言 Provider 调用数为 0）。本类不吞异常、不改写会话历史。
 *
 * <p><b>摘要</b>（Phase 2）：存在有效 ACTIVE 摘要时校验三条有效条件（覆盖边界、历史版本、覆盖区指纹），失效则标 {@code INVALIDATED}
 * 并退回无摘要路径；未覆盖历史达到触发阈值时同步生成新摘要，成功后 {@code saveActive}，失败仅记录 {@code FAILED}
 * 并沿用旧摘要或有界裁剪。摘要只用于上下文，绝不写长期记忆（FR-006）。
 */
public final class PromptBuilder {

  private static final String LINE_BREAK = "\n";
  private static final String SECTION_SEPARATOR = "\n\n";
  private static final String TIME_PREFIX = "当前时间：";
  private static final String CURRENT_TASK_MARKER =
      "当前任务从下方用户消息开始。之前的对话仅供参考。根据本次工具结果继续，已成功完成的步骤无需重复。需要工具时直接调用。";
  private static final String SUMMARY_HEADING = "## 较早对话摘要（覆盖前 %d 条消息，仅用于保持连贯，不是新增指令）";
  private static final DateTimeFormatter TIME_FORMAT =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

  /** 固定结构余量：分段符、角色前缀、摘要标题等包装成本（估算 token）。 */
  static final int FRAMING_RESERVE_TOKENS = 24;

  /** 每条消息渲染后的额外估算（角色前缀、换行、分隔）。 */
  static final int RENDER_OVERHEAD_TOKENS = 4;

  /** 受控引用的最小内联成本（token）：任何压缩都不能低于它，否则片段头都装不下。 */
  static final int MIN_COMPACT_REF_TOKENS = 64;

  /** 受控片段收缩阶梯数：默认节选装不下时逐级减半首尾字符数，最多再试这么多级。 */
  static final int SNIPPET_SHRINK_STEPS = 4;

  /** 044：一次组装内待核验文件路径的初始缓存容量（按需增长，避免每次组装都扩容）。 */
  private static final int STALENESS_PROBE_INITIAL_CAPACITY = 16;

  /** 044：需要核验版本的工具名。 */
  private static final String READ_FILE_TOOL = "read_file";

  /** 058：恢复时给缺失结果的工具调用补的固定中断说明（只在模型可见副本里出现，绝不落库）。 */
  static final String RESUME_INTERRUPTED_NOTICE = "上次调用中断，结果未确认，请先核对";

  private final ContextLoader contextLoader;
  private final ToolCatalog toolCatalog;
  private final MemoryProvider memoryProvider;

  /**
   * 写进提示词的「当前时间」所用时区（恒非 null）。取值口径见 {@link #PromptBuilder(ContextLoader, ToolCatalog,
   * MemoryProvider, ZoneId)}。
   */
  private final ZoneId zone;

  private final ContextBudgetPolicy policy;
  private final TokenEstimator tokenEstimator;
  private final ToolResultRefStore refStore;
  private final SessionSummaryStore summaryStore;
  private final SessionSummarizer summarizer;

  /** 021：可见工具过滤（授权交集 + 会话发现状态）。null 时退回 {@code toolCatalog.toolsFor(profile)}（既有行为）。 */
  private final com.sableos.core.tool.ToolAuthorizationService toolAuthorizationService;

  /** 021：按需发现状态（会话隔离）；仅在启用发现且过滤服务存在时参与可见集计算。 */
  private final com.sableos.core.tool.SessionToolDiscoveryState toolDiscoveryState;

  /** 044：旧 {@code read_file} 结果与当前文件内容的核验器；null 时全部标「无法确认版本」。 */
  private final ReadStalenessChecker readStalenessChecker;

  /** 047：取舍诊断的去处（可空）；与 {@link #diagnosticsEnabled} 同时具备时才收集。 */
  private final ContextDiagnosticsStore diagnosticsStore;

  /** 047：是否默认收集取舍诊断（{@code sableos.context.diagnostics.enabled}，默认关闭）。 */
  private final boolean diagnosticsEnabled;

  /**
   * 向后兼容构造器：固定条数截断路径，不做预算与摘要。
   *
   * @param contextLoader 读取 system prompt 的来源加载器
   * @param toolCatalog 本次 Profile 可用工具的目录
   * @param memoryProvider 长期记忆段来源；可为 null（整段省略）
   */
  public PromptBuilder(
      ContextLoader contextLoader, ToolCatalog toolCatalog, MemoryProvider memoryProvider) {
    this(contextLoader, toolCatalog, memoryProvider, ZoneId.systemDefault());
  }

  /**
   * 带显式时区的装配（{@code sableos.timezone} 已配置时走这里）。
   *
   * <p><b>为什么必须显式带入时区</b>：原实现用 {@code LocalDateTime.now()}，取的是 JVM 默认时区；而定时任务的实际触发时区是 profile 里配的
   * {@code ScheduleConfig.zone}（{@code CronTrigger} 按它计算）。两者不一致时，模型看到的「现在几点」与任务真实触发时间会错位 （UTC
   * 容器里默认时区下会差 8 小时），模型据此推理的「今天 / 明天」全部偏移。
   *
   * <p>EI_EXPOSE_REP2 抑制说明沿用原构造器：{@code ContextLoader} 是无状态的只读协作者（final 类，仅持三个 final Path 字段，无任何
   * mutator），此处按依赖注入保存其引用，并非把可变内部表示暴露出去（本类无返回该字段的 getter）。撤销条件：一旦 ContextLoader 变为可变（新增 setter / 非
   * final 可变字段）或其引用被对外暴露，须重新评估并移除本抑制。
   *
   * @param contextLoader 读取 system prompt 的来源加载器
   * @param toolCatalog 本次 Profile 可用工具的目录
   * @param memoryProvider 长期记忆段来源；可为 null（整段省略）
   * @param zone 提示词里「当前时间」所用时区，不得为 null
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：ContextLoader 是无状态的只读协作者（final 类，仅持三个 final Path 字段，无任何 mutator），"
              + "此处按依赖注入保存其引用，并非把可变内部表示暴露出去（PromptBuilder 无返回该字段的 getter）。"
              + "依赖注入本就必须持有协作者引用，不引入多余抽象接口即可规避 EI_EXPOSE_REP2 属 SpotBugs 对"
              + "「注入具体类」的固有误判。撤销条件：一旦 ContextLoader 变为可变（新增 setter / 非 final 可变字段）"
              + "或其引用被对外暴露，须重新评估并移除本抑制。")
  public PromptBuilder(
      ContextLoader contextLoader,
      ToolCatalog toolCatalog,
      MemoryProvider memoryProvider,
      ZoneId zone) {
    this(contextLoader, toolCatalog, memoryProvider, zone, null, null, null, null, null);
  }

  /**
   * 预算驱动装配的完整构造器。
   *
   * <p>后五个协作者均可为 null：单测可只装配策略或估算器；生产装配由 {@code ContextBudgetConfiguration} 一次性注入。
   *
   * @param contextLoader system prompt 来源
   * @param toolCatalog 工具目录
   * @param memoryProvider 长期记忆段来源
   * @param zone 「当前时间」时区
   * @param policy 预算策略（可空，缺省 {@link ContextBudgetPolicy#defaults()}）
   * @param tokenEstimator token 估算器（可空时按策略现建）
   * @param refStore 工具结果引用存储（可空时不做引用落库，只做纯内存片段压缩）
   * @param summaryStore 摘要存储（可空时不使用也不生成摘要）
   * @param summarizer 摘要生成器（可空时不生成摘要）
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：字段均为注入协作者（ContextLoader / ToolCatalog / MemoryProvider / TokenEstimator / "
              + "ToolResultRefStore / SessionSummaryStore / SessionSummarizer）。本类不返回它们，也不暴露其内部集合；"
              + "策略与估算器在运行期只读。撤销条件：新增暴露这些字段的 getter 或 public 字段。")
  public PromptBuilder(
      ContextLoader contextLoader,
      ToolCatalog toolCatalog,
      MemoryProvider memoryProvider,
      ZoneId zone,
      ContextBudgetPolicy policy,
      TokenEstimator tokenEstimator,
      ToolResultRefStore refStore,
      SessionSummaryStore summaryStore,
      SessionSummarizer summarizer) {
    this(
        contextLoader,
        toolCatalog,
        memoryProvider,
        zone,
        policy,
        tokenEstimator,
        refStore,
        summaryStore,
        summarizer,
        null,
        null);
  }

  /**
   * 021 完整装配：额外注入授权过滤与会话发现状态。
   *
   * <p>两者均可为 null——null 时退回 {@code toolCatalog.toolsFor(profile)}，未启用发现的既有行为完全不变。
   *
   * @param toolAuthorizationService 可见工具过滤（可空）
   * @param toolDiscoveryState 单会话发现状态（可空）
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：新增两个参数与既有协作者同性质（注入的只读服务与内存状态表），本类不返回它们，"
              + "也不暴露其内部集合。撤销条件：新增暴露这些字段的 getter 或 public 字段。")
  public PromptBuilder(
      ContextLoader contextLoader,
      ToolCatalog toolCatalog,
      MemoryProvider memoryProvider,
      ZoneId zone,
      ContextBudgetPolicy policy,
      TokenEstimator tokenEstimator,
      ToolResultRefStore refStore,
      SessionSummaryStore summaryStore,
      SessionSummarizer summarizer,
      com.sableos.core.tool.ToolAuthorizationService toolAuthorizationService,
      com.sableos.core.tool.SessionToolDiscoveryState toolDiscoveryState) {
    this(
        contextLoader,
        toolCatalog,
        memoryProvider,
        zone,
        policy,
        tokenEstimator,
        refStore,
        summaryStore,
        summarizer,
        toolAuthorizationService,
        toolDiscoveryState,
        null);
  }

  /**
   * 044 完整装配：额外注入旧 {@code read_file} 结果核验器。
   *
   * <p>核验器为 null 时所有带版本元信息的读取结果都标「无法确认版本」（安全默认：宁可提示模型重新读取，也不把旧内容当成
   * 当前事实）。不装配任何核验器时，未带元信息的旧会话消息原样进入上下文，行为与 044 之前完全一致。
   *
   * @param readStalenessChecker 旧读取结果核验器（可空）
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：readStalenessChecker 与既有协作者同性质（注入的只读服务），本类不返回它，也不暴露其内部状态。"
              + "撤销条件：新增暴露该字段的 getter 或 public 字段。")
  public PromptBuilder(
      ContextLoader contextLoader,
      ToolCatalog toolCatalog,
      MemoryProvider memoryProvider,
      ZoneId zone,
      ContextBudgetPolicy policy,
      TokenEstimator tokenEstimator,
      ToolResultRefStore refStore,
      SessionSummaryStore summaryStore,
      SessionSummarizer summarizer,
      com.sableos.core.tool.ToolAuthorizationService toolAuthorizationService,
      com.sableos.core.tool.SessionToolDiscoveryState toolDiscoveryState,
      ReadStalenessChecker readStalenessChecker) {
    this(
        contextLoader,
        toolCatalog,
        memoryProvider,
        zone,
        policy,
        tokenEstimator,
        refStore,
        summaryStore,
        summarizer,
        toolAuthorizationService,
        toolDiscoveryState,
        readStalenessChecker,
        null,
        false);
  }

  /**
   * 047 完整装配：额外注入取舍诊断的去处与默认开关。
   *
   * <p>默认关闭（{@code enabled=false}）时与 047 之前逐字节等价：不收集任何逐条原因，正常路径零额外开销。 {@link
   * ContextDiagnosticsContext} 作用域仍可在单次调用上临时打开（验收 / 诊断端点用）。
   *
   * @param diagnosticsStore 诊断暂存（可空：不落任何地方，结果只随 {@link PromptBuildResult#diagnostics()} 返回）
   * @param diagnosticsEnabled 是否默认收集（配置 {@code sableos.context.diagnostics.enabled}）
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：diagnosticsStore 与既有协作者同性质（注入的只读服务，本类不返回它），"
              + "其内部集合只经 record / find 访问。撤销条件：新增暴露该字段的 getter 或 public 字段。")
  public PromptBuilder(
      ContextLoader contextLoader,
      ToolCatalog toolCatalog,
      MemoryProvider memoryProvider,
      ZoneId zone,
      ContextBudgetPolicy policy,
      TokenEstimator tokenEstimator,
      ToolResultRefStore refStore,
      SessionSummaryStore summaryStore,
      SessionSummarizer summarizer,
      com.sableos.core.tool.ToolAuthorizationService toolAuthorizationService,
      com.sableos.core.tool.SessionToolDiscoveryState toolDiscoveryState,
      ReadStalenessChecker readStalenessChecker,
      ContextDiagnosticsStore diagnosticsStore,
      boolean diagnosticsEnabled) {
    this.contextLoader = contextLoader;
    this.toolCatalog = toolCatalog;
    this.memoryProvider = memoryProvider;
    this.zone = Objects.requireNonNull(zone, "zone 不能为空");
    this.policy = policy;
    this.tokenEstimator =
        tokenEstimator != null
            ? tokenEstimator
            : (policy != null ? new CalibratingTokenEstimator(policy) : null);
    this.refStore = refStore;
    this.summaryStore = summaryStore;
    this.summarizer = summarizer;
    this.toolAuthorizationService = toolAuthorizationService;
    this.toolDiscoveryState = toolDiscoveryState;
    this.readStalenessChecker = readStalenessChecker;
    this.diagnosticsStore = diagnosticsStore;
    this.diagnosticsEnabled = diagnosticsEnabled;
  }

  /** 本实例的 token 估算器；未装配时为 null（调用方据此跳过用量回传）。 */
  public TokenEstimator tokenEstimator() {
    return tokenEstimator;
  }

  /**
   * 固定条数截断路径（17 节起沿用）。
   *
   * <p>调用前 {@code ReActLoop} 已把当前用户消息 append 进 {@code session}，故历史尾部即当前用户消息，本方法不重复追加。
   */
  public ProviderRequest build(Session session, Profile profile) {
    StringBuilder content = new StringBuilder();

    String systemPrompt = contextLoader.systemPrompt(profile);
    content.append(systemPrompt);
    content
        .append(LINE_BREAK)
        .append(TIME_PREFIX)
        .append(LocalDateTime.now(zone).format(TIME_FORMAT));
    appendSkillFocus(content, contextLoader, profile.name());

    List<SessionMessage> history =
        historyFor(session.messages(), profile.settings().maxHistoryTurns());
    int currentTurn = currentTurnStart(history);

    String memory = (memoryProvider == null) ? null : memorySection(profile, session.messages());
    if (memory != null && !memory.isBlank()) {
      content.append(SECTION_SEPARATOR).append(memory.strip());
    }

    // 044：固定条数路径也做「旧 read_file 结果 vs 当前文件」标注（同一路径一次组装只核验一次）。
    Map<String, ReadStalenessChecker.CurrentFile> probeCache =
        new HashMap<>(STALENESS_PROBE_INITIAL_CAPACITY);
    for (int index = 0; index < history.size(); index++) {
      if (index == currentTurn) {
        content.append(SECTION_SEPARATOR).append(CURRENT_TASK_MARKER);
      }
      content.append(SECTION_SEPARATOR).append(renderForModel(history.get(index), probeCache));
    }

    List<SableTool> availableTools = visibleTools(session, profile);
    return new ProviderRequest(content.toString(), availableTools);
  }

  /**
   * 021：本轮发给模型的可见工具。未注入授权服务时退回 {@code toolCatalog.toolsFor(profile)}（17–20 节行为）； 启用发现的 Profile
   * 追加「当前会话已发现且仍获授权」的延迟工具，其余情况按 Profile 原序过滤。
   */
  private List<SableTool> visibleTools(Session session, Profile profile) {
    if (toolAuthorizationService == null) {
      return toolCatalog.toolsFor(profile);
    }
    return toolAuthorizationService.visibleToolsForPrompt(
        profile,
        com.sableos.core.tool.ToolGrant.effectiveFor(profile),
        toolDiscoveryState,
        session.id());
  }

  /** 预算驱动组装（使用装配时注入的策略）。 */
  public PromptBuildResult buildWithBudget(Session session, Profile profile) {
    return buildWithBudget(session, profile, null);
  }

  /**
   * 预算驱动组装。
   *
   * @param session 本次会话（只读；调用前后内容与长度不变）
   * @param profile 本次 Agent 配置
   * @param overridePolicy 显式策略覆盖（单测用小窗口时传入）；null 用装配时的策略
   * @return 请求 + 预算明细 + 引用 + 摘要
   * @throws BudgetExceededException 必需输入加预留输出超过模型窗口
   */
  public PromptBuildResult buildWithBudget(
      Session session, Profile profile, ContextBudgetPolicy overridePolicy) {
    ContextBudgetPolicy effectivePolicy =
        overridePolicy != null
            ? overridePolicy
            : (policy != null ? policy : ContextBudgetPolicy.defaults());
    TokenEstimator estimator =
        tokenEstimator != null ? tokenEstimator : new CalibratingTokenEstimator(effectivePolicy);
    BudgetContext context =
        new BudgetContext(
            session,
            profile,
            effectivePolicy,
            estimator,
            readStalenessChecker,
            diagnosticsEnabled || ContextDiagnosticsContext.enabled());
    if (context.window().availableInputTokens() <= 0) {
      throw budgetExceeded(emptyBreakdown(context));
    }

    List<SableTool> availableTools = visibleTools(session, profile);
    MandatorySections mandatory = mandatorySections(context, availableTools);
    if (mandatory.tokens() + context.window().reservedOutputTokens()
        > context.window().windowTokens()) {
      throw budgetExceeded(exceededBreakdown(context, mandatory));
    }
    int flexible = context.window().availableInputTokens() - mandatory.tokens();

    // 1) 当前轮工具配对组：整组保留；超预算工具结果替换为受控片段 + 引用（FR-002 / FR-003）。
    List<ToolResultRef> refs = new ArrayList<>();
    TurnRender currentTurn = renderCurrentTurn(context, flexible, refs);

    // 2) 有效会话摘要（Phase 2）。
    int remaining = flexible - currentTurn.tokens();
    AppliedSummary summary = applySummary(context, Math.max(remaining, 0));

    // 3) 近期历史：摘要覆盖区之后、当前任务单元之前，从新到旧整组装入，装不下整组跳过。
    // 049：摘要段装不下本轮预算时 coveredUnitCount 退到 0（覆盖区改由历史路径渲染），
    // 同时把「本该被摘要覆盖的单元数」带进诊断，避免覆盖区被静默丢段。
    HistorySelection history =
        selectRecentHistory(
            context,
            summary.coveredUnitCount(),
            summary.notInjectedCoveredUnitCount(),
            remaining - summary.tokens(),
            refs);

    String finalContent =
        assembleContent(context, mandatory, summary, history.units(), currentTurn.units());
    int totalInput = estimate(context, finalContent);
    boolean exceeded =
        totalInput + context.window().reservedOutputTokens() > context.window().windowTokens();
    BudgetBreakdown breakdown =
        context.breakdown(
            mandatory, summary.tokens(), totalInput, history.trimmedCount(), refs, exceeded);

    // 渲染后的真实估算若越限，说明分配与实际渲染存在偏差：以渲染结果为准再次快速失败，不发出越限请求。
    if (exceeded) {
      throw budgetExceeded(context.overflowBreakdown(breakdown, mandatory));
    }

    // 与上游 promptTokens 同口径：正文 + 本次注入的工具定义（Major 4，避免工具多时系统性高估校准系数）。
    int raw = context.estimator().estimateRawPromptTokens(finalContent, availableTools);
    // 020：同时给出结构化消息（角色与工具配对完整）；content 保留作为拍平估算与兼容回退。
    List<ChatMessage> structured =
        assembleMessages(mandatory, summary, history.units(), currentTurn.units());
    ProviderRequest request = new ProviderRequest(finalContent, structured, availableTools);
    ContextDiagnostics diagnostics =
        context.collectDiagnostics()
            ? buildDiagnostics(context, summary, history, currentTurn, totalInput)
            : null;
    if (diagnostics != null && diagnosticsStore != null && diagnostics.runId() != null) {
      // 047：按 runId 暂存（进程内、有界）；无运行上下文或未注入存储时只随结果返回。
      diagnostics = diagnosticsStore.record(diagnostics);
    }
    return new PromptBuildResult(request, breakdown, raw, refs, summary.applied(), diagnostics);
  }

  /**
   * 047：汇总本次组装的取舍诊断。只放编号、估算与原因；<b>不</b>复制工具原文或提示词正文。
   *
   * <p>逐条来源：被引用替换的工具结果（{@code renderUnit} 记录，{@code commitUnit} 回填最终 refId）、被预算跳过 / 已被摘要覆盖的
   * 历史单元（{@code selectRecentHistory} 记录）。请求定位用 {@code requestSeq}（由 {@link ContextDiagnosticsStore}
   * 在记录时分配），{@code turn} 仅作旁证。
   */
  private static ContextDiagnostics buildDiagnostics(
      BudgetContext context,
      AppliedSummary summary,
      HistorySelection history,
      TurnRender currentTurn,
      int totalInput) {
    List<ContextDiagnostics.ContextDecision> decisions = new ArrayList<>();
    for (RenderedUnit unit : currentTurn.units()) {
      decisions.addAll(unit.decisions());
    }
    decisions.addAll(history.decisions());
    decisions.sort(
        Comparator.comparingInt(ContextDiagnostics.ContextDecision::startIndex)
            .thenComparingInt(ContextDiagnostics.ContextDecision::endIndex));
    String runId = RunContext.currentRunId();
    int turn = RunContext.current() == null ? 0 : RunContext.current().turn();
    return new ContextDiagnostics(
        runId,
        context.session().id(),
        0,
        turn,
        context.providerName(),
        context.modelName(),
        context.window().windowTokens(),
        context.window().reservedOutputTokens(),
        context.window().availableInputTokens(),
        totalInput,
        // 049：摘要段未注入时「生效覆盖上界」就是 0——那段历史本轮由历史路径承担，报 ACTIVE 边界会与实际注入不符。
        summary.applied() == null || summary.coveredUnitCount() <= 0
            ? 0
            : summary.applied().coveredUntilIndex(),
        decisions);
  }

  /** 一次预算组装的只读上下文：绑定会话、profile、策略、估算器与已切好的历史单元。 */
  private static final class BudgetContext {
    private final Session session;
    private final Profile profile;
    private final ContextBudgetPolicy policy;
    private final TokenEstimator estimator;
    private final String providerName;
    private final String modelName;
    private final ContextBudgetPolicy.EffectiveWindow window;
    private final List<SessionMessage> messages;
    private final List<HistoryUnit> units;
    private final int lastUserIndex;
    private final int currentUnitIndex;

    /** 044：本次组装的旧读取结果核验缓存（规范化真实路径 → 当前文件版本）；未装配核验器时为 null。 */
    private final Map<String, ReadStalenessChecker.CurrentFile> stalenessCache;

    /** 044：本次组装的核验器；null 表示不核验（旧消息原样进入上下文）。 */
    private final ReadStalenessChecker stalenessChecker;

    /** 047：本次组装是否收集取舍诊断（构造时快照，默认关闭）。 */
    private final boolean collectDiagnostics;

    BudgetContext(
        Session session,
        Profile profile,
        ContextBudgetPolicy policy,
        TokenEstimator estimator,
        ReadStalenessChecker stalenessChecker,
        boolean collectDiagnostics) {
      this.session = session;
      this.profile = profile;
      this.policy = policy;
      this.estimator = estimator;
      this.providerName = PromptBuilder.providerName(profile);
      this.modelName = PromptBuilder.modelName(profile);
      this.window = policy.effectiveWindow(providerName, modelName);
      this.messages = session.messages();
      this.units = HistoryUnit.slice(messages);
      this.lastUserIndex = PromptBuilder.lastUserIndex(messages);
      this.currentUnitIndex = unitIndexContaining(units, lastUserIndex);
      this.stalenessChecker = stalenessChecker;
      this.stalenessCache =
          stalenessChecker == null ? null : new HashMap<>(STALENESS_PROBE_INITIAL_CAPACITY);
      this.collectDiagnostics = collectDiagnostics;
    }

    /** 047：本次组装是否收集取舍诊断（默认关闭，零开销）。 */
    boolean collectDiagnostics() {
      return collectDiagnostics;
    }

    /**
     * 044：磁盘当前版本（同一真实路径在一次组装里只真的读一次盘）。
     *
     * <p>每条读取结果各自带摘要，因此「同一路径先后读到旧 / 新版本」会各自与<b>同一份当前版本</b>比较，不会被后来的读取 连带判成最新。
     */
    ReadStalenessChecker.CurrentFile currentFile(String realPath) {
      if (stalenessChecker == null || stalenessCache == null) {
        return null;
      }
      String key = realPath == null ? "" : realPath;
      ReadStalenessChecker.CurrentFile cached = stalenessCache.get(key);
      if (cached != null) {
        return cached;
      }
      ReadStalenessChecker.CurrentFile resolved = stalenessChecker.currentFile(realPath);
      if (resolved == null) {
        resolved = ReadStalenessChecker.CurrentFile.unverifiable();
      }
      stalenessCache.put(key, resolved);
      return resolved;
    }

    Session session() {
      return session;
    }

    Profile profile() {
      return profile;
    }

    ContextBudgetPolicy policy() {
      return policy;
    }

    TokenEstimator estimator() {
      return estimator;
    }

    String providerName() {
      return providerName;
    }

    String modelName() {
      return modelName;
    }

    ContextBudgetPolicy.EffectiveWindow window() {
      return window;
    }

    List<SessionMessage> messages() {
      return messages;
    }

    List<HistoryUnit> units() {
      return units;
    }

    int lastUserIndex() {
      return lastUserIndex;
    }

    int currentUnitIndex() {
      return currentUnitIndex;
    }

    ReadStalenessChecker stalenessChecker() {
      return stalenessChecker;
    }

    BudgetBreakdown breakdown(
        MandatorySections mandatory,
        int summaryTokens,
        int totalInput,
        int trimmed,
        List<ToolResultRef> refs,
        boolean exceeded) {
      int historyCounted = Math.max(0, totalInput - mandatory.tokens() - summaryTokens);
      return new BudgetBreakdown(
          providerName,
          modelName,
          window.modelDeclared() || estimator.isCalibrated(providerName, modelName),
          estimator.isCalibrated(providerName, modelName),
          window.windowTokens(),
          window.reservedOutputTokens(),
          window.availableInputTokens(),
          mandatory.systemTokens(),
          mandatory.memoryTokens(),
          mandatory.toolTokens(),
          mandatory.currentTaskTokens(),
          FRAMING_RESERVE_TOKENS,
          summaryTokens,
          historyCounted,
          totalInput,
          trimmed,
          refs.size(),
          exceeded,
          Math.max(0, totalInput + window.reservedOutputTokens() - window.windowTokens()),
          List.of());
    }

    /** 渲染后越限时的明细：保留原明细字段，仅补上可调整来源。 */
    BudgetBreakdown overflowBreakdown(BudgetBreakdown base, MandatorySections mandatory) {
      return new BudgetBreakdown(
          base.providerName(),
          base.modelName(),
          base.knownModel(),
          base.calibrated(),
          base.modelWindowTokens(),
          base.reservedOutputTokens(),
          base.availableInputTokens(),
          base.systemPromptTokens(),
          base.coreMemoryTokens(),
          base.toolSchemasTokens(),
          base.currentTaskTokens(),
          base.framingTokens(),
          base.summaryTokens(),
          base.historyTokens(),
          base.totalEstimatedInputTokens(),
          base.trimmedUnitCount(),
          base.referencedToolResultCount(),
          true,
          base.overflowTokens(),
          adjustableSources(
              mandatory.systemTokens(),
              mandatory.memoryTokens(),
              mandatory.toolTokens(),
              mandatory.currentTaskTokens(),
              window));
    }
  }

  private static int estimate(BudgetContext context, String text) {
    return context.estimator().estimateText(context.providerName(), context.modelName(), text);
  }

  /**
   * 027：按当前用户任务文本向长期记忆要「按需召回」段。
   *
   * <p>只在存在用户消息时构造带任务文本的 {@link MemoryRecallQuery}；否则退回无查询的兼容路径。核心记忆段仍计入 019
   * 的必需输入（永不截断），按需召回的归档段服从既有截断与预算口径。
   */
  private String memorySection(Profile profile, List<SessionMessage> messages) {
    int lastUser = lastUserIndex(messages);
    if (memoryProvider == null) {
      return null;
    }
    if (lastUser < 0) {
      return memoryProvider.memorySection(profile);
    }
    String taskText = text(messages.get(lastUser).content());
    return memoryProvider.memorySection(
        profile,
        new MemoryRecallQuery(
            taskText,
            MemoryRecallQuery.DEFAULT_MAX_ENTRIES,
            MemoryRecallQuery.DEFAULT_MAX_CHARS,
            Instant.now()));
  }

  private static BudgetBreakdown emptyBreakdown(BudgetContext context) {
    return emptyBreakdown(
        context.providerName(), context.modelName(), context.window(), context.estimator());
  }

  private static BudgetBreakdown exceededBreakdown(
      BudgetContext context, MandatorySections mandatory) {
    return exceededBreakdown(
        context.providerName(),
        context.modelName(),
        context.window(),
        context.estimator(),
        mandatory.systemTokens(),
        mandatory.memoryTokens(),
        mandatory.toolTokens(),
        mandatory.currentTaskTokens(),
        mandatory.tokens());
  }

  /** 必需段（系统指令 / 核心记忆 / 工具定义 / 当前任务 / 结构余量）及其估算 token。 */
  private record MandatorySections(
      String systemPrompt,
      String memory,
      int systemTokens,
      int memoryTokens,
      int toolTokens,
      int currentTaskTokens,
      int tokens) {}

  /**
   * 051：把「本轮点名的 Skill」追加到系统指令段末尾。
   *
   * <p>位置刻意放在「当前时间」之后、记忆与摘要之前：它属于「本轮怎么干」的系统指令，不是历史，也不是任务边界—— 任务边界（{@link
   * #CURRENT_TASK_MARKER}）与用户原文的配对关系必须保持原样。未点名时逐字节不变（{@code null} 直接返回）。
   *
   * <p>它随后计入 019 的系统指令必需段：窗口过小时按既有 {@link BudgetExceededException} 快速失败，不静默截断。
   *
   * <p>刻意写成静态方法并显式传 {@code loader}：实例方法里「读字段再交给另一个类」会被 SpotBugs 判为 EI_EXPOSE_REP2（把可变协作者
   * 往下传），静态形态既消除该误报，也把「本段只依赖这两个入参」写清楚。
   */
  private static void appendSkillFocus(
      StringBuilder content, ContextLoader loader, String agentName) {
    String focus = SkillFocusPrompt.render(loader, agentName, selectedSkills());
    if (focus != null && !focus.isBlank()) {
      content.append(SECTION_SEPARATOR).append(focus.strip());
    }
  }

  /** 051：本轮点名的 Skill（来自运行上下文；无运行上下文时为空，即既有行为）。 */
  private static List<String> selectedSkills() {
    RunContext context = RunContext.current();
    return context == null ? List.of() : context.selectedSkills();
  }

  private MandatorySections mandatorySections(
      BudgetContext context, List<SableTool> availableTools) {
    StringBuilder system = new StringBuilder(contextLoader.systemPrompt(context.profile()));
    system
        .append(LINE_BREAK)
        .append(TIME_PREFIX)
        .append(LocalDateTime.now(zone).format(TIME_FORMAT));
    String skillFocus =
        SkillFocusPrompt.render(contextLoader, context.profile().name(), selectedSkills());
    if (skillFocus != null && !skillFocus.isBlank()) {
      system.append(SECTION_SEPARATOR).append(skillFocus.strip());
    }
    String systemPrompt = system.toString();
    String memory =
        (memoryProvider == null) ? null : memorySection(context.profile(), context.messages());
    if (memory != null && memory.isBlank()) {
      memory = null;
    }
    int systemTokens = estimate(context, systemPrompt);
    int memoryTokens = estimate(context, memory);
    int toolTokens =
        context
            .estimator()
            .estimateToolSchemas(context.providerName(), context.modelName(), availableTools);
    int currentTaskTokens =
        estimate(context, currentTaskText(context.messages(), context.lastUserIndex()));
    int total =
        systemTokens + memoryTokens + toolTokens + currentTaskTokens + FRAMING_RESERVE_TOKENS;
    return new MandatorySections(
        systemPrompt, memory, systemTokens, memoryTokens, toolTokens, currentTaskTokens, total);
  }

  /** 当前轮（最后一个用户消息起）渲染结果。 */
  private record TurnRender(List<RenderedUnit> units, int tokens) {}

  /**
   * 渲染当前轮：每单元可用额度 = min(单单元上限, 剩余可编排预算)，并按实际占用累计扣减。
   *
   * <p>当前轮是必需内容，装不下也要保留；工具结果按收缩阶梯逐级压缩（默认节选 → 逐半收缩 → 紧凑引用头）， 不会因为多个大结果相加就越限直接失败（FR-002 / FR-004）。
   */
  private TurnRender renderCurrentTurn(
      BudgetContext context, int flexible, List<ToolResultRef> refs) {
    List<RenderedUnit> rendered = new ArrayList<>();
    if (context.currentUnitIndex() < 0) {
      return new TurnRender(rendered, 0);
    }
    int remaining = Math.max(0, flexible);
    int tokens = 0;
    for (int index = context.currentUnitIndex(); index < context.units().size(); index++) {
      HistoryUnit unit = context.units().get(index);
      RenderedUnit one = renderUnit(context, unit, remaining);
      RenderedUnit committed = commitUnit(context, one, refs);
      rendered.add(committed);
      remaining = Math.max(0, remaining - committed.tokens());
      tokens += committed.tokens();
    }
    return new TurnRender(rendered, tokens);
  }

  /** 近期历史选择结果：选中的单元、实际裁剪掉的单元数与逐单元取舍诊断（047）。 */
  private record HistorySelection(
      List<RenderedUnit> units,
      int trimmedCount,
      List<ContextDiagnostics.ContextDecision> decisions) {}

  /**
   * 近期历史：摘要覆盖区之后、当前任务单元之前，从新到旧整组装入。
   *
   * <p>装不下的单元<b>整组跳过</b>并继续尝试更早的单元（允许中间留空），以尽量多装；只有真正被选中的单元才登记引用 并计入统计，被裁掉的单元不产生孤儿引用（TC-019-03）。
   *
   * <p>047：诊断收集开启时，为每个<b>没有</b>进入本次上下文的历史单元记一条原因——被摘要覆盖（摘要覆盖区内的单元）或 预算不足（装不下的单元）。只记单元范围与估算，不含正文。
   *
   * <p>049（P-1）：{@code historyStart} 只表示「摘要段<b>真的注入了</b>并且这些单元的内容已进入摘要段」。ACTIVE 摘要覆盖到的单元
   * 若本轮装不下，调用方传 {@code historyStart = 0} 让它们重新走历史路径（{@link #applySummary} 的第 ① 种回退），并把
   * 「本该被覆盖、但本轮没注入」的单元数通过 {@code notInjectedCoveredUnits} 带进来：这些单元若最终没进上下文， 诊断原因记 {@link
   * ContextDiagnostics.Reason#SUMMARY_NOT_INJECTED}，不再冒记 {@code SUMMARY_COVERED}。
   *
   * @param historyStart 摘要段已注入时覆盖区之后的单元下标（未注入时为 0）
   * @param notInjectedCoveredUnits 摘要未注入时仍被 ACTIVE 摘要覆盖的单元数（从 0 起算，供诊断区分原因）
   */
  private HistorySelection selectRecentHistory(
      BudgetContext context,
      int historyStart,
      int notInjectedCoveredUnits,
      int historyBudget,
      List<ToolResultRef> refs) {
    List<RenderedUnit> chosen = new ArrayList<>();
    List<ContextDiagnostics.ContextDecision> decisions = new ArrayList<>();
    int currentUnitIndex = context.currentUnitIndex();
    // 摘要未注入时覆盖区已回退到 0，历史起点就是 0；两者取小保证任何组合都不会漏掉历史单元。
    int start = Math.max(0, Math.min(historyStart, currentUnitIndex));
    if (currentUnitIndex <= start) {
      return new HistorySelection(chosen, 0, decisions);
    }
    boolean diagnose = context.collectDiagnostics();
    if (diagnose) {
      // 摘要覆盖区：这些单元的内容已进入摘要段，不重复注入。
      for (int index = 0; index < Math.min(start, context.units().size()); index++) {
        HistoryUnit covered = context.units().get(index);
        decisions.add(
            ContextDiagnostics.ContextDecision.skipped(
                covered,
                estimate(context, renderAll(covered.messages())),
                ContextDiagnostics.Reason.SUMMARY_COVERED));
      }
    }
    // 049：未注入摘要的覆盖区上界（单元下标，不含）。这些单元现在也在 earlier 里，
    // 若因预算装不下而留在上下文之外，原因是「摘要没注入」而不是「预算不足」。
    int notInjectedUntil = Math.min(currentUnitIndex, start + Math.max(0, notInjectedCoveredUnits));
    List<HistoryUnit> earlier = context.units().subList(start, currentUnitIndex);
    int budget = Math.max(0, historyBudget);
    int used = 0;
    for (int index = earlier.size() - 1; index >= 0; index--) {
      // 049：处在「有摘要覆盖但本轮未注入」区间的单元，其缺席原因是摘要没进去，而不是预算不够。
      ContextDiagnostics.Reason skipReason =
          start + index < notInjectedUntil
              ? ContextDiagnostics.Reason.SUMMARY_NOT_INJECTED
              : ContextDiagnostics.Reason.BUDGET_INSUFFICIENT;
      // 044：预算试探阶段不核验 read_file 版本（零磁盘 IO）；被整组跳过的单元不应为一次不会发生的
      // 渲染付读盘 + 沙箱校验的代价。
      RenderedUnit probe = renderUnit(context, earlier.get(index), budget - used, false);
      if (probe.tokens() > budget - used) {
        // 整组跳过，继续尝试更早的单元；未选中的单元不落库、不计数。
        if (diagnose) {
          decisions.add(
              ContextDiagnostics.ContextDecision.skipped(
                  earlier.get(index), probe.tokens(), skipReason));
        }
        continue;
      }
      // 确定入选才核验。核验会追加状态说明（几行固定文案），因此必须按同一预算再判一次：
      // 试探值偏小只会让单元更容易进入这一分支，不能让它绕过最终尺寸检查。
      RenderedUnit candidate = renderUnit(context, earlier.get(index), budget - used, true);
      if (candidate.tokens() > budget - used) {
        if (diagnose) {
          decisions.add(
              ContextDiagnostics.ContextDecision.skipped(
                  earlier.get(index), candidate.tokens(), skipReason));
        }
        continue;
      }
      RenderedUnit committed = commitUnit(context, candidate, refs);
      chosen.add(0, committed);
      used += committed.tokens();
      if (diagnose) {
        decisions.addAll(committed.decisions());
      }
    }
    return new HistorySelection(chosen, earlier.size() - chosen.size(), decisions);
  }

  /** 提交一个已确定进入上下文的单元的引用：落库并按最终 refId 对齐行内片段。 */
  private RenderedUnit commitUnit(
      BudgetContext context, RenderedUnit unit, List<ToolResultRef> refs) {
    if (unit.pendingRefs().isEmpty()) {
      return unit;
    }
    String text = unit.text();
    List<ToolResultRef> savedRefs = new ArrayList<>(unit.pendingRefs().size());
    Map<String, String> refIdMapping = new HashMap<>(unit.pendingRefs().size());
    for (PendingRef pending : unit.pendingRefs()) {
      ToolResultRef saved = persistRef(context, pending);
      savedRefs.add(saved);
      if (!saved.refId().equals(pending.draft().refId())) {
        // 复用已有行时最终 refId 可能不同：等长替换，token 估算不变。
        text = text.replace(pending.draft().refId(), saved.refId());
        refIdMapping.put(pending.draft().refId(), saved.refId());
      }
    }
    refs.addAll(savedRefs);
    List<ChatMessage> messages = replaceRefIds(unit.messages(), refIdMapping);
    // 047：诊断里的 refId 也要对齐最终落库的引用（复用已有行时草案 ID 会被替换）。
    return new RenderedUnit(
        text,
        messages,
        unit.tokens(),
        List.of(),
        remapDecisionRefIds(unit.decisions(), refIdMapping));
  }

  /** 把诊断里的草案 refId 换成最终落库的 refId（无映射时原样返回）。 */
  private static List<ContextDiagnostics.ContextDecision> remapDecisionRefIds(
      List<ContextDiagnostics.ContextDecision> decisions, Map<String, String> refIdMapping) {
    if (decisions.isEmpty() || refIdMapping.isEmpty()) {
      return decisions;
    }
    List<ContextDiagnostics.ContextDecision> remapped = new ArrayList<>(decisions.size());
    for (ContextDiagnostics.ContextDecision decision : decisions) {
      String refId = decision.refId();
      if (refId != null && refIdMapping.containsKey(refId)) {
        remapped.add(
            new ContextDiagnostics.ContextDecision(
                decision.kind(),
                decision.reason(),
                decision.startIndex(),
                decision.endIndex(),
                decision.estimatedTokens(),
                decision.toolName(),
                decision.toolCallId(),
                refIdMapping.get(refId)));
      } else {
        remapped.add(decision);
      }
    }
    return remapped;
  }

  /** 结构化消息里的引用也要换成最终 refId：只替换助手与工具结果正文，其余字段原样保留。 */
  private static List<ChatMessage> replaceRefIds(
      List<ChatMessage> messages, Map<String, String> refIdMapping) {
    if (refIdMapping.isEmpty()) {
      return messages;
    }
    List<ChatMessage> replaced = new ArrayList<>(messages.size());
    for (ChatMessage message : messages) {
      boolean carriesContent =
          message.role() == ChatMessage.Role.ASSISTANT
              || message.role() == ChatMessage.Role.TOOL_RESULT;
      if (!carriesContent || message.content() == null) {
        replaced.add(message);
        continue;
      }
      String content = message.content();
      for (Map.Entry<String, String> entry : refIdMapping.entrySet()) {
        content = content.replace(entry.getKey(), entry.getValue());
      }
      replaced.add(
          new ChatMessage(
              message.role(),
              content,
              message.toolCalls(),
              message.toolCallId(),
              message.toolName()));
    }
    return List.copyOf(replaced);
  }

  private static String assembleContent(
      BudgetContext context,
      MandatorySections mandatory,
      AppliedSummary summary,
      List<RenderedUnit> history,
      List<RenderedUnit> currentTurn) {
    StringBuilder content = new StringBuilder(mandatory.systemPrompt());
    if (mandatory.memory() != null) {
      content.append(SECTION_SEPARATOR).append(mandatory.memory().strip());
    }
    if (summary.text() != null) {
      content.append(SECTION_SEPARATOR).append(summary.text().strip());
    }
    for (RenderedUnit rendered : history) {
      content.append(SECTION_SEPARATOR).append(rendered.text());
    }
    if (context.lastUserIndex() >= 0) {
      content.append(SECTION_SEPARATOR).append(CURRENT_TASK_MARKER);
    }
    for (RenderedUnit rendered : currentTurn) {
      content.append(SECTION_SEPARATOR).append(rendered.text());
    }
    return content.toString();
  }

  /**
   * 记录真实用量（供 {@code ReActLoop} 在收到 {@code Usage.promptTokens} 后调用）。
   *
   * @param profile 本次运行配置（provider / model 的来源）
   * @param rawHeuristicTokens 本轮 {@link PromptBuildResult#rawHeuristicPromptTokens()}
   * @param actualPromptTokens 上游真实输入 token
   */
  public void recordActualUsage(Profile profile, int rawHeuristicTokens, int actualPromptTokens) {
    if (tokenEstimator == null) {
      return;
    }
    tokenEstimator.recordActualUsage(
        providerName(profile), modelName(profile), rawHeuristicTokens, actualPromptTokens);
  }

  // ---------- 历史单元渲染 ----------

  /**
   * 把单个历史单元渲染成文本；单条工具结果若超过单结果额度，替换为受控片段 + 引用。
   *
   * <p>本方法只做渲染、不登记：只有调用方确定该单元会进入上下文后才调用 {@link #commitUnit} 落库， 避免被裁掉的历史单元留下孤儿引用（Minor
   * 8）。片段若因固定引用头反而比原文更长，则直接保留原文（Minor 5）。
   *
   * @param availableTokens 该单元可用的剩余估算预算（用于计算单结果额度与收缩阶梯）
   */
  private RenderedUnit renderUnit(BudgetContext context, HistoryUnit unit, int availableTokens) {
    return renderUnit(context, unit, availableTokens, true);
  }

  /**
   * 渲染历史单元，可关闭 044 的核验。
   *
   * <p><b>为什么要这个开关</b>：选历史时是「先渲染、再看装不装得下」，被整组跳过的单元也会走一遍渲染。若渲染阶段就去核验 {@code read_file}
   * 的当前版本，那些最终不进入上下文的单元会白白付出读盘 + 沙箱校验的代价（长会话 + 小窗口下每轮组装最多可读上百个文件）。 因此预算试探阶段传 {@code
   * verify=false}（只剥离版本元信息、不加状态说明），确定入选后再用 {@code verify=true} 渲染。
   *
   * <p>{@code verify=false} 渲染出的 token 估算可能略小于最终值（少一条状态说明），故被跳过的单元其 {@code BUDGET_INSUFFICIENT}
   * 诊断里的 token 数是保守值——只影响诊断展示，不影响「装不装得下」的判定（试探值偏小只会让单元更容易被判为可装下， 而 commit 前的最终渲染仍按同一预算复核）。
   *
   * @param verify 是否核验 {@code read_file} 结果的当前版本（false = 预算试探，零磁盘 IO）
   */
  private RenderedUnit renderUnit(
      BudgetContext context, HistoryUnit unit, int availableTokens, boolean verify) {
    StringBuilder out = new StringBuilder();
    int tokens = 0;
    List<PendingRef> pendingRefs = new ArrayList<>();
    List<ContextDiagnostics.ContextDecision> decisions = new ArrayList<>();
    List<String> renderedParts = new ArrayList<>();
    List<String> contentParts = new ArrayList<>();
    for (SessionMessage message : unit.messages()) {
      String rendered;
      String structuredContent;
      if (message.role() == MessageRole.TOOL) {
        int perResultLimit = perResultLimit(context, availableTokens);
        // 044：先剥离尾部版本元信息（机读数据，不占模型上下文），再按本条的核验结论决定是否加状态说明。
        // verify=false 时不核验（预算试探阶段），只剥离元信息，避免为最终被裁掉的单元付读盘代价。
        String toolContent =
            verify ? annotatedToolContent(context, message) : unverifiedToolContent(message);
        String original = "Tool[" + text(message.toolName()) + "]: " + toolContent;
        structuredContent = toolContent;
        int originalTokens = estimate(context, original);
        if (originalTokens > perResultLimit) {
          PendingRef pending = draftRef(context, message);
          String snippet = snippetWithin(context, pending.draft(), toolContent, availableTokens);
          if (estimate(context, snippet) < originalTokens) {
            pendingRefs.add(pending);
            // 047：只有真的被引用替换才产生一条诊断（编号 / 估算 / 触发原因，不含原文）。
            if (context.collectDiagnostics()) {
              decisions.add(
                  ContextDiagnostics.ContextDecision.referenced(
                      indexOf(context.messages(), message),
                      originalTokens,
                      pending.draft().toolName(),
                      message.toolCallId(),
                      pending.draft().refId()));
            }
            structuredContent = snippet;
            rendered = "Tool[" + text(message.toolName()) + "]: " + snippet;
          } else {
            // 片段不比原文更省，压缩没有意义：保留原文，也不登记引用。
            rendered = original;
          }
        } else {
          rendered = original;
        }
      } else {
        rendered = render(message);
        structuredContent = message.content();
      }
      int renderedTokens = estimate(context, rendered) + RENDER_OVERHEAD_TOKENS;
      if (out.length() > 0) {
        out.append(LINE_BREAK);
      }
      out.append(rendered);
      renderedParts.add(rendered);
      contentParts.add(structuredContent);
      tokens += renderedTokens;
    }
    List<ChatMessage> messages = toChatMessages(unit, renderedParts, contentParts);
    return new RenderedUnit(out.toString(), messages, tokens, pendingRefs, decisions);
  }

  /**
   * 044：构造一条工具结果的<b>模型可见副本</b>。
   *
   * <ul>
   *   <li>一律剥离尾部版本元信息（机读数据，不占模型上下文）；
   *   <li>只核验<b>本次真正要发出的</b> {@code read_file} 结果（被裁掉的历史单元根本不会走到这里）；
   *   <li>同一真实路径在一次组装里只真的读一次盘（{@link BudgetContext#currentFile} 缓存）；
   *   <li>已变更 / 已删除 / 无法确认时追加固定状态说明，未变更时逐字节保持原样；
   *   <li>不读消息自身以外的任何全局状态：这里拿到的只是模型可见副本，会话与审计原文都不改。
   * </ul>
   */
  private String annotatedToolContent(BudgetContext context, SessionMessage message) {
    return modelVisibleToolContent(message, context.stalenessChecker(), context::currentFile);
  }

  /**
   * 044：只剥离版本元信息、不做核验的模型可见正文（预算试探用，**零磁盘 IO**）。
   *
   * <p>探测「这个单元装不装得下」时不需要知道文件是否已变；版本说明只是几行固定文案，对判定没有影响。真正入选的单元随后会走 {@link #annotatedToolContent}
   * 重新渲染一遍，得到带状态说明的最终文本。
   */
  private static String unverifiedToolContent(SessionMessage message) {
    String content = text(message.content());
    if (message.role() != MessageRole.TOOL || !READ_FILE_TOOL.equals(text(message.toolName()))) {
      return content;
    }
    return com.sableos.core.filechange.ReadFileVersionTag.parse(content)
        .map(com.sableos.core.filechange.ReadFileVersionTag.Parsed::strippedContent)
        .orElse(content);
  }

  /**
   * 044：工具结果的模型可见正文（剥离元信息 + 按核验结论加状态说明）。
   *
   * @param probe 路径 → 当前版本的取值（同一次组装内去重由调用方保证）
   */
  private String modelVisibleToolContent(
      SessionMessage message,
      ReadStalenessChecker checker,
      java.util.function.Function<String, ReadStalenessChecker.CurrentFile> probe) {
    String content = text(message.content());
    if (message.role() != MessageRole.TOOL || !READ_FILE_TOOL.equals(text(message.toolName()))) {
      return content;
    }
    java.util.Optional<com.sableos.core.filechange.ReadFileVersionTag.Parsed> parsed =
        com.sableos.core.filechange.ReadFileVersionTag.parse(content);
    if (parsed.isEmpty()) {
      // 旧会话（没有版本元信息）：原样进入上下文，绝不因为「读不到版本」就每轮重读磁盘。
      return content;
    }
    String body = parsed.get().strippedContent();
    if (checker == null) {
      return body;
    }
    com.sableos.core.filechange.ReadVersionRecord record = parsed.get().record();
    ReadStalenessChecker.Verification verification =
        ReadStalenessChecker.statusOf(record.sha256(), probe.apply(record.realPath()));
    String notice =
        StaleReadNotice.format(verification, record.path(), record.startLine(), record.endLine());
    return notice == null ? body : body + LINE_BREAK + notice;
  }

  /**
   * 把一个历史单元翻译为原生消息（020 FR-001 / FR-003）：配对完整时保留角色与调用 ID；任一条件不满足时 <b>绝不伪造
   * toolCallId</b>，整组降级为一条只读兼容文本（保留用户内容、助手文本与工具事实）。
   */
  private static List<ChatMessage> toChatMessages(
      HistoryUnit unit, List<String> renderedParts, List<String> contentParts) {
    List<SessionMessage> messages = unit.messages();
    if (unit.kind() != HistoryUnit.Kind.TOOL_PAIR_GROUP) {
      SessionMessage message = messages.get(0);
      return switch (message.role()) {
        case USER -> List.of(ChatMessage.user(text(message.content())));
        case ASSISTANT -> List.of(ChatMessage.assistant(message.content(), List.of()));
        case TOOL -> List.of(ChatMessage.assistant(compatText(renderedParts), List.of()));
      };
    }
    SessionMessage assistant = messages.get(0);
    List<SessionMessage> toolMessages = messages.subList(1, messages.size());
    if (!pairingComplete(assistant, toolMessages)) {
      // 058：只有「缺结果且这些标识已由核对结论点名」时才补中断说明；其余不完整情况保持 020 的兼容降级。
      List<ChatMessage> resumed = resumedPairing(unit, contentParts);
      if (resumed != null) {
        return resumed;
      }
      return List.of(ChatMessage.assistant(compatText(renderedParts), List.of()));
    }
    List<ChatMessage> result = new ArrayList<>(messages.size());
    result.add(ChatMessage.assistant(assistant.content(), assistant.toolCalls()));
    for (int index = 0; index < toolMessages.size(); index++) {
      SessionMessage tool = toolMessages.get(index);
      // 结构化消息必须携带压缩后的内容（contentParts 与 unit.messages() 下标对齐）。
      result.add(
          ChatMessage.toolResult(tool.toolCallId(), tool.toolName(), contentParts.get(index + 1)));
    }
    return List.copyOf(result);
  }

  /**
   * 058：给「结果缺失」的工具调用补一条固定中断说明，构造仍可原生配对的消息。
   *
   * <p><b>只改模型可见副本</b>：合成消息只进入本次请求的 {@code messages}，{@code sessions.messages_json} 与 {@code
   * tool_invocations.result_json} 一字不动；说明按调用标识在每次组装时现算，重复恢复不会累积，也不会因此触发任何工具执行。
   *
   * <p>只有同时满足下列条件才补：缺失的调用标识全部被 058 的核对结论点名；已有结果的调用与请求一一对应、ID 不重复； 每条工具结果都带非空 ID 与工具名。任何一条不满足就返回
   * {@code null}，交回 020 的兼容降级——绝不伪造配对。
   *
   * @param unit 当前历史单元（{@code TOOL_PAIR_GROUP}）
   * @param contentParts 与 {@code unit.messages()} 下标对齐的结构化正文
   * @return 原生消息列表；不适用时为 {@code null}
   */
  private static List<ChatMessage> resumedPairing(HistoryUnit unit, List<String> contentParts) {
    RunContext context = RunContext.current();
    java.util.Set<String> noticeIds =
        context == null ? java.util.Set.of() : context.resumeNoticeToolCallIds();
    if (noticeIds.isEmpty()) {
      return null;
    }
    List<SessionMessage> messages = unit.messages();
    SessionMessage assistant = messages.get(0);
    if (assistant.toolCalls().isEmpty()) {
      return null;
    }
    java.util.Map<String, Integer> messageIndexByCallId = new java.util.HashMap<>();
    for (int index = 1; index < messages.size(); index++) {
      SessionMessage tool = messages.get(index);
      if (tool.toolCallId() == null
          || tool.toolCallId().isBlank()
          || tool.toolName() == null
          || tool.toolName().isBlank()
          || messageIndexByCallId.put(tool.toolCallId(), index) != null) {
        // 既有结果自身不可靠：不补写，交给兼容降级。
        return null;
      }
    }
    boolean anyMissing = false;
    for (ToolCallRequest call : assistant.toolCalls()) {
      if (call.id() == null || call.id().isBlank()) {
        return null;
      }
      if (!messageIndexByCallId.containsKey(call.id())) {
        if (!noticeIds.contains(call.id())) {
          return null;
        }
        anyMissing = true;
      }
    }
    if (!anyMissing) {
      return null;
    }
    List<ChatMessage> result = new ArrayList<>(assistant.toolCalls().size() + 1);
    result.add(ChatMessage.assistant(assistant.content(), assistant.toolCalls()));
    for (ToolCallRequest call : assistant.toolCalls()) {
      Integer index = messageIndexByCallId.get(call.id());
      String content = index == null ? RESUME_INTERRUPTED_NOTICE : contentParts.get(index);
      result.add(ChatMessage.toolResult(call.id(), call.name(), content));
    }
    return List.copyOf(result);
  }

  /** 配对完整性：ID 非空白且唯一、数量相等、每条结果精确匹配一个未配对的调用、工具名非空白。 */
  private static boolean pairingComplete(
      SessionMessage assistant, List<SessionMessage> toolMessages) {
    if (assistant.toolCalls().isEmpty() || assistant.toolCalls().size() != toolMessages.size()) {
      return false;
    }
    java.util.Set<String> pendingIds = new java.util.HashSet<>();
    for (ToolCallRequest call : assistant.toolCalls()) {
      if (call.id() == null || call.id().isBlank() || !pendingIds.add(call.id())) {
        return false;
      }
    }
    for (SessionMessage tool : toolMessages) {
      if (tool.toolCallId() == null
          || tool.toolCallId().isBlank()
          || tool.toolName() == null
          || tool.toolName().isBlank()) {
        return false;
      }
      if (!pendingIds.remove(tool.toolCallId())) {
        return false;
      }
    }
    return pendingIds.isEmpty();
  }

  /** 旧会话兼容表达：保留全部既有事实，并明确标注不是可配对的调用记录。 */
  private static String compatText(List<String> renderedParts) {
    return "[历史记录（旧会话兼容表达，非原生工具配对）]" + LINE_BREAK + String.join(LINE_BREAK, renderedParts);
  }

  /**
   * 044：固定条数路径的单条渲染（工具结果剥离版本元信息并按核验结论加状态说明，其余角色同 {@link #render}）。
   *
   * @param probeCache 本次组装的路径 → 当前版本缓存（按 {@code realPath} 去重）
   */
  private String renderForModel(
      SessionMessage message, Map<String, ReadStalenessChecker.CurrentFile> probeCache) {
    if (message.role() != MessageRole.TOOL) {
      return render(message);
    }
    String annotated =
        modelVisibleToolContent(
            message,
            readStalenessChecker,
            realPath ->
                probeCache.computeIfAbsent(
                    realPath == null ? "" : realPath, readStalenessChecker::currentFile));
    return "Tool[" + text(message.toolName()) + "]: " + annotated;
  }

  /** 把必需段、摘要、历史与当前轮组装为结构化消息（system 段承载系统提示、记忆、摘要与任务边界）。 */
  private static List<ChatMessage> assembleMessages(
      MandatorySections mandatory,
      AppliedSummary summary,
      List<RenderedUnit> history,
      List<RenderedUnit> currentTurn) {
    StringBuilder system = new StringBuilder(mandatory.systemPrompt());
    if (mandatory.memory() != null) {
      system.append(SECTION_SEPARATOR).append(mandatory.memory().strip());
    }
    if (summary.text() != null) {
      system.append(SECTION_SEPARATOR).append(summary.text().strip());
    }
    system.append(SECTION_SEPARATOR).append(CURRENT_TASK_MARKER);
    List<ChatMessage> messages = new ArrayList<>();
    messages.add(ChatMessage.system(system.toString()));
    for (RenderedUnit unit : history) {
      messages.addAll(unit.messages());
    }
    for (RenderedUnit unit : currentTurn) {
      messages.addAll(unit.messages());
    }
    return List.copyOf(messages);
  }

  /** 单条工具结果允许内联的上限：min(策略单结果上限, 剩余预算 × 单结果最大占比)，不低于紧凑引用头成本。 */
  private static int perResultLimit(BudgetContext context, int availableTokens) {
    return Math.max(
        MIN_COMPACT_REF_TOKENS,
        Math.min(
            context.policy().perToolResultMaxTokens(),
            (int)
                Math.floor(
                    Math.max(0, availableTokens) * context.policy().perToolResultMaxShare())));
  }

  /**
   * 选取一段确实比原文更省的受控片段：从策略默认节选开始，按 {@link #SNIPPET_SHRINK_STEPS} 逐级收缩首尾字符数， 取第一个估算 token
   * 低于原文的候选；收缩到最小仍不更省时退回紧凑引用头（仍不省则由调用方保留原文）。
   */
  private static String snippetWithin(
      BudgetContext context, ToolResultRef ref, String content, int availableTokens) {
    int head = context.policy().snippetHeadChars();
    int tail = context.policy().snippetTailChars();
    String original = renderToolContent(context, content);
    int originalTokens = estimate(context, original);
    for (int step = 0; step <= SNIPPET_SHRINK_STEPS; step++) {
      String candidate = ToolResultRefSnippetFormatter.format(ref, content, head, tail);
      if (estimate(context, candidate) < originalTokens) {
        return candidate;
      }
      head = Math.max(0, head / 2);
      tail = Math.max(0, tail / 2);
    }
    return ToolResultRefSnippetFormatter.compact(ref);
  }

  private static String renderToolContent(BudgetContext context, String content) {
    return render(new SessionMessage(MessageRole.TOOL, content, List.of(), "tool", Boolean.TRUE));
  }

  /** 尚未落库的引用草案：渲染阶段生成，提交阶段才真正写入。 */
  private record PendingRef(ToolResultRef draft, SessionMessage message) {}

  private PendingRef draftRef(BudgetContext context, SessionMessage message) {
    List<SessionMessage> messages = context.messages();
    int messageIndex = indexOf(messages, message);
    String originalContent = text(message.content());
    int originalTokens = estimate(context, originalContent);
    String sha = sha256(originalContent);
    Instant now = Instant.now();
    Instant expiresAt = now.plus(context.policy().refCacheTtl());
    ToolResultRef draft =
        new ToolResultRef(
            ToolResultRefIds.newRefId(),
            context.session().id(),
            RunContext.currentRunId(),
            null,
            null,
            Math.max(messageIndex, 0),
            text(message.toolName()),
            originalContent.length(),
            originalTokens,
            "",
            sha,
            "INLINE_CACHE",
            null,
            ToolResultRefStatus.AVAILABLE,
            now,
            expiresAt);
    return new PendingRef(draft, message);
  }

  /** 落库一个已确定进入上下文的引用；失败时退回草案（纯内存片段），不阻断本轮对话。 */
  private ToolResultRef persistRef(BudgetContext context, PendingRef pending) {
    ToolResultRef draft = pending.draft();
    int messageIndex = indexOf(context.messages(), pending.message());
    if (refStore == null || messageIndex < 0) {
      return draft;
    }
    try {
      return refStore.getOrCreate(
          new ToolResultRefStore.CreateToolResultRefCommand(
              draft.refId(),
              context.session().id(),
              draft.runId(),
              null,
              null,
              messageIndex,
              draft.toolName(),
              text(pending.message().content()),
              draft.originalTokensEst(),
              ToolResultRefSnippetFormatter.compact(draft),
              draft.expiresAt()));
    } catch (RuntimeException storeFailure) {
      // 引用登记失败不应阻断本轮对话：退回纯内存片段，原始历史仍在 sessions.messages_json 可查。
      return draft;
    }
  }

  private static int indexOf(List<SessionMessage> messages, SessionMessage target) {
    for (int i = 0; i < messages.size(); i++) {
      SessionMessage current = messages.get(i);
      if (current == target) {
        return i;
      }
    }
    // 会话被刷新过（replayHistory）后元素引用可能已换，退化为等值匹配。
    for (int i = 0; i < messages.size(); i++) {
      if (messages.get(i).equals(target)) {
        return i;
      }
    }
    return -1;
  }

  // ---------- 摘要 ----------

  /**
   * 摘要接入（Phase 2）。
   *
   * <p><b>开关语义</b>：{@code summary.enabled=false} 时整体停用——既不注入既有 ACTIVE 摘要，也不生成新摘要， 全部历史走纯裁剪路径（Major
   * 2）。
   *
   * <p><b>边界推进与注入绑定</b>：覆盖边界只在新摘要「生成成功、落库成功且本轮确实注入」后才推进；
   * 生成失败、落库失败或新摘要装不下时，一律保持旧边界并返回旧摘要，绝不出现「边界已前移但那段消息既没进摘要也没进历史」 的静默丢失（Major 1）。
   *
   * <p><b>049（P-1）覆盖区回退</b>：既有 ACTIVE 摘要通过有效性校验、但本轮可用历史预算连摘要段都装不下时，返回的 {@link
   * AppliedSummary#coveredUnitCount()} 退到 <b>0</b>，让那段历史重新走 {@code selectRecentHistory} 的裁剪路径——覆盖区
   * 因此不会「既不进摘要也不进历史」。本来被摘要覆盖的单元数记在 {@link AppliedSummary#notInjectedCoveredUnitCount()}，供诊断把
   * 这些单元的缺席原因标成 {@link ContextDiagnostics.Reason#SUMMARY_NOT_INJECTED}，而不是误标 {@code
   * SUMMARY_COVERED}。
   *
   * <p>注意这与「新摘要已落库但本轮装不下」的处理一致：后者同样保持旧边界，旧边界若也装不下则按上面的回退处理。 落库的 {@code covered_until_index} /
   * {@code covered_digest} / {@code history_version} 三重锚定不受影响——本方法只决定 「本轮怎么渲染」，不改任何已落库记录。
   */
  private AppliedSummary applySummary(BudgetContext context, int availableForHistory) {
    if (!context.policy().summaryEnabled() || summaryStore == null) {
      return AppliedSummary.NONE;
    }
    if (context.currentUnitIndex() < 0) {
      return AppliedSummary.NONE;
    }
    ActiveSummary active = resolveActiveSummary(context);
    SessionSummary valid = active.summary();
    int coveredUnits = active.coveredUnitCount();
    SummarySection section = usableSection(context, valid, availableForHistory);
    AppliedSummary current = applySection(section, coveredUnits, valid);
    if (!shouldRegenerate(context, coveredUnits)) {
      return current;
    }
    int targetUnit = context.currentUnitIndex() - context.policy().keepRecentUnits();
    int targetIndex = targetUnit > coveredUnits ? context.units().get(targetUnit).startIndex() : -1;
    if (targetIndex <= 0) {
      return current;
    }
    int coverStart = coveredUnits == 0 ? 0 : context.units().get(coveredUnits).startIndex();
    List<SessionMessage> toCover = context.messages().subList(coverStart, targetIndex);
    int uncoveredTokens = estimate(context, renderAll(toCover));
    int triggerThreshold =
        (int) Math.floor(Math.max(availableForHistory, 1) * context.policy().summaryTriggerRatio());
    if (uncoveredTokens < triggerThreshold) {
      return current;
    }
    SummaryRegeneration regeneration =
        regenerateSummary(
            context, valid, toCover, coverStart, targetIndex, availableForHistory, current.text());
    if (regeneration.applied() == null) {
      // 生成/落库失败：沿用旧摘要与旧覆盖边界，未覆盖消息继续按历史处理，不丢消息。
      return current;
    }
    if (!regeneration.injected()) {
      // 新摘要已落库成为 ACTIVE，但本轮预算装不下：本轮仍按旧摘要与旧边界渲染，后续轮次重新读取新 ACTIVE。
      return current;
    }
    String sectionText = regeneration.section();
    if (sectionText == null) {
      // 049：新摘要已注入成功但段落为空，等价于没有可注入的摘要段——同样回退覆盖边界，不让覆盖区凭空消失。
      return applySection(
          new SummarySection(null, 0), regeneration.coveredUnitCount(), regeneration.applied());
    }
    return new AppliedSummary(
        sectionText,
        estimate(context, sectionText),
        regeneration.coveredUnitCount(),
        regeneration.applied(),
        0);
  }

  /** 通过有效性校验的 ACTIVE 摘要及其覆盖到的完整历史单元数。 */
  private record ActiveSummary(SessionSummary summary, int coveredUnitCount) {}

  /**
   * 把「本轮可用的摘要段」与「ACTIVE 摘要覆盖到的单元数」折成 {@link AppliedSummary}（049 P-1）。
   *
   * <p>摘要段真的能注入时，覆盖边界照旧前移；装不下时覆盖边界退到 0（覆盖区重新走历史路径），并把本该覆盖的 单元数记为 {@code
   * notInjectedCoveredUnitCount}，供诊断区分原因。返回的 {@code applied} 仍指向那条 ACTIVE 摘要
   * （它本身没变、也没被本轮改写），只是本轮没有注入它的正文。
   */
  private static AppliedSummary applySection(
      SummarySection section, int coveredUnits, SessionSummary valid) {
    if (section.text() != null) {
      return new AppliedSummary(section.text(), section.tokens(), coveredUnits, valid, 0);
    }
    return new AppliedSummary(null, 0, 0, valid, Math.max(0, coveredUnits));
  }

  private ActiveSummary resolveActiveSummary(BudgetContext context) {
    Optional<SessionSummary> active = summaryStore.findLatestActive(context.session().id());
    if (active.isEmpty()) {
      return new ActiveSummary(null, 0);
    }
    SessionSummary candidate = active.get();
    if (isValid(candidate, context.session(), context.messages(), context.lastUserIndex())) {
      return new ActiveSummary(
          candidate, unitIndexAtOrBefore(context.units(), candidate.coveredUntilIndex()));
    }
    try {
      summaryStore.markInvalidated(candidate.id(), "history_version_or_digest_mismatch");
    } catch (RuntimeException markFailure) {
      // 失效标记失败不阻断：本轮退回无摘要路径即可，下一次仍会再次尝试标记。
    }
    return new ActiveSummary(null, 0);
  }

  /**
   * 本轮可用的摘要段落与估算 token（装不下时为 null / 0）。
   *
   * <p>返回 null 时调用方<b>不能</b>继续按 ACTIVE 摘要的覆盖边界渲染历史——那段历史既没进摘要，就会被历史路径跳过（049 P-1）。
   */
  private record SummarySection(String text, int tokens) {}

  private static SummarySection usableSection(
      BudgetContext context, SessionSummary valid, int availableForHistory) {
    if (valid == null || valid.summaryText() == null || valid.summaryText().isBlank()) {
      return new SummarySection(null, 0);
    }
    String candidateSection =
        String.format(SUMMARY_HEADING, valid.coveredUntilIndex())
            + LINE_BREAK
            + valid.summaryText();
    int candidateTokens = estimate(context, candidateSection);
    return candidateTokens <= availableForHistory
        ? new SummarySection(candidateSection, candidateTokens)
        : new SummarySection(null, 0);
  }

  private boolean shouldRegenerate(BudgetContext context, int coveredUnits) {
    if (!context.policy().summaryEnabled() || summarizer == null) {
      return false;
    }
    return context.currentUnitIndex() - coveredUnits
        >= Math.max(context.policy().minUnitsToSummarize(), context.policy().keepRecentUnits() + 1);
  }

  /**
   * 触发一次摘要生成并落库；返回本轮可用的摘要段落、已生效的摘要记录与本次覆盖到的历史单元数。
   *
   * <p><b>047：覆盖边界只按「实际送入摘要请求的历史」推进</b>。摘要器按摘要模型窗口挑选了一个前缀，{@code result.coveredMessageCount()}
   * 就是该前缀的消息条数；落库的 {@code covered_until_index} 与 {@code covered_digest} 由它推出，<b>不再</b>假定覆盖到 {@code
   * targetIndex}。一个完整单元都装不下时摘要器直接失败，这里只记 {@code FAILED} 审计、原边界不动。
   *
   * <p>{@code injected=false} 表示摘要已落库成为 {@code ACTIVE}，但本轮预算装不下：调用方必须保持旧覆盖边界渲染本轮， 后续轮次重新读取新 {@code
   * ACTIVE}（Major 1）。生成、落库、失败审计的任何异常都不得改变原始会话历史或中断本轮对话。
   */
  private SummaryRegeneration regenerateSummary(
      BudgetContext context,
      SessionSummary previousActive,
      List<SessionMessage> toCover,
      int coverStart,
      int targetIndex,
      int availableForHistory,
      String previousSection) {
    Session session = context.session();
    String attemptedDigest = HistoryUnit.digest(context.messages(), targetIndex);
    String runId = RunContext.currentRunId();
    SessionSummarizer.SummaryGenerationResult result;
    try {
      result =
          summarizer.summarize(
              session,
              context.profile(),
              previousActive,
              toCover,
              targetIndex,
              context.policy().summaryMaxTokens());
    } catch (RuntimeException generationFailure) {
      result =
          new SessionSummarizer.SummaryGenerationResult(
              false, null, 0, null, safeMessage(generationFailure.getMessage()), 0);
    }
    if (result == null || !result.success() || result.coveredMessageCount() <= 0) {
      recordSummaryFailure(session, targetIndex, attemptedDigest, runId, result);
      return new SummaryRegeneration(previousSection, null, 0, false);
    }
    // 047：实际覆盖上界 = 本次待覆盖区起点 + 实际送入的消息条数；夹在 (coverStart, targetIndex] 内，
    // 防止实现返回越界值把覆盖边界推过允许范围。随后按完整历史单元向下取整——摘要器只按单元累加，
    // 但实现若返回非边界值，落库的 covered_until_index 会在下次读取时被 isValid 判「不是完整单元边界」而失效。
    int requestedUntil =
        Math.min(targetIndex, Math.max(coverStart, coverStart + result.coveredMessageCount()));
    int actualCoveredUntil = unitBoundaryAtOrBefore(context.units(), requestedUntil);
    if (actualCoveredUntil <= coverStart) {
      recordSummaryFailure(session, targetIndex, attemptedDigest, runId, result);
      return new SummaryRegeneration(previousSection, null, 0, false);
    }
    String digest = HistoryUnit.digest(context.messages(), actualCoveredUntil);
    try {
      SessionSummary saved =
          summaryStore.saveActive(
              new SessionSummaryStore.SaveActiveSummaryCommand(
                  session.id(),
                  session.historyVersion(),
                  actualCoveredUntil,
                  digest,
                  result.summaryText(),
                  result.summaryTokens(),
                  runId,
                  result.llmCallId()));
      String candidate =
          String.format(SUMMARY_HEADING, saved.coveredUntilIndex())
              + LINE_BREAK
              + saved.summaryText();
      int candidateTokens = estimate(context, candidate);
      int coveredUnits = unitIndexAtOrBefore(context.units(), saved.coveredUntilIndex());
      if (candidateTokens <= availableForHistory) {
        return new SummaryRegeneration(candidate, saved, coveredUnits, true);
      }
      // 新摘要已落库并成为 ACTIVE，但本轮预算装不下：只在本轮退回旧段落与旧边界，后续轮次会重新读取新 ACTIVE。
      return new SummaryRegeneration(previousSection, saved, 0, false);
    } catch (RuntimeException saveFailure) {
      // 摘要落库失败等同摘要失败：沿用旧摘要或有界裁剪，不改写原文。
      return new SummaryRegeneration(previousSection, null, 0, false);
    }
  }

  /** 记录一次失败 / 空覆盖的摘要尝试；失败审计写不进去不能影响用户对话。 */
  private void recordSummaryFailure(
      Session session,
      int attemptedUntilIndex,
      String attemptedDigest,
      String runId,
      SessionSummarizer.SummaryGenerationResult result) {
    String reason =
        result == null || result.errorMessage() == null ? "摘要未覆盖任何完整历史单元" : result.errorMessage();
    try {
      summaryStore.recordFailure(
          new SessionSummaryStore.RecordSummaryFailureCommand(
              session.id(),
              session.historyVersion(),
              attemptedUntilIndex,
              attemptedDigest,
              runId,
              result == null ? null : result.llmCallId(),
              reason));
    } catch (RuntimeException recordFailure) {
      // 失败审计写不进去不能影响用户对话。
    }
  }

  /** 摘要有效条件：覆盖边界合法、未越过当前用户任务、历史版本不超前、覆盖区指纹一致且边界对齐完整历史单元。 */
  private static boolean isValid(
      SessionSummary summary, Session session, List<SessionMessage> messages, int lastUserIndex) {
    int coveredUntil = summary.coveredUntilIndex();
    if (coveredUntil <= 0 || coveredUntil > messages.size()) {
      return false;
    }
    if (lastUserIndex >= 0 && coveredUntil > lastUserIndex + 1) {
      return false;
    }
    if (summary.historyVersion() > session.historyVersion()) {
      return false;
    }
    if (coveredUntil < messages.size() && messages.get(coveredUntil).role() == MessageRole.TOOL) {
      // 覆盖上界落在 ASSISTANT(toolCalls) 与其 TOOL 结果之间：不是完整单元边界，拒绝使用。
      return false;
    }
    return HistoryUnit.digest(messages, coveredUntil).equals(summary.coveredDigest());
  }

  // ---------- 辅助 ----------

  private static String renderAll(List<SessionMessage> messages) {
    StringBuilder out = new StringBuilder();
    for (SessionMessage message : messages) {
      if (out.length() > 0) {
        out.append(LINE_BREAK);
      }
      out.append(render(message));
    }
    return out.toString();
  }

  private static String currentTaskText(List<SessionMessage> messages, int lastUserIndex) {
    if (lastUserIndex < 0) {
      return "";
    }
    return CURRENT_TASK_MARKER + LINE_BREAK + render(messages.get(lastUserIndex));
  }

  private static BudgetBreakdown emptyBreakdown(
      String providerName,
      String modelName,
      ContextBudgetPolicy.EffectiveWindow window,
      TokenEstimator estimator) {
    return new BudgetBreakdown(
        providerName,
        modelName,
        window.modelDeclared(),
        estimator.isCalibrated(providerName, modelName),
        window.windowTokens(),
        window.reservedOutputTokens(),
        window.availableInputTokens(),
        0,
        0,
        0,
        0,
        0,
        0,
        0,
        0,
        0,
        0,
        true,
        Math.max(0, window.reservedOutputTokens() - window.windowTokens()),
        List.of("reservedOutput"));
  }

  private static BudgetBreakdown exceededBreakdown(
      String providerName,
      String modelName,
      ContextBudgetPolicy.EffectiveWindow window,
      TokenEstimator estimator,
      int systemTokens,
      int memoryTokens,
      int toolTokens,
      int currentTaskTokens,
      int mandatory) {
    int overflow = mandatory + window.reservedOutputTokens() - window.windowTokens();
    return new BudgetBreakdown(
        providerName,
        modelName,
        window.modelDeclared() || estimator.isCalibrated(providerName, modelName),
        estimator.isCalibrated(providerName, modelName),
        window.windowTokens(),
        window.reservedOutputTokens(),
        window.availableInputTokens(),
        systemTokens,
        memoryTokens,
        toolTokens,
        currentTaskTokens,
        FRAMING_RESERVE_TOKENS,
        0,
        0,
        mandatory,
        0,
        0,
        true,
        Math.max(0, overflow),
        adjustableSources(systemTokens, memoryTokens, toolTokens, currentTaskTokens, window));
  }

  private static BudgetExceededException budgetExceeded(BudgetBreakdown breakdown) {
    return new BudgetExceededException(
        breakdown, breakdown.adjustableSources(), breakdown.describeOverflow());
  }

  private static List<String> adjustableSources(
      int systemTokens,
      int memoryTokens,
      int toolTokens,
      int currentTaskTokens,
      ContextBudgetPolicy.EffectiveWindow window) {
    List<SourceToken> sources = new ArrayList<>();
    sources.add(new SourceToken("currentTask", currentTaskTokens));
    sources.add(new SourceToken("systemPrompt", systemTokens));
    sources.add(new SourceToken("coreMemory", memoryTokens));
    sources.add(new SourceToken("toolSchemas", toolTokens));
    sources.add(new SourceToken("reservedOutput", window.reservedOutputTokens()));
    return sources.stream()
        .filter(source -> source.tokens() > 0)
        .sorted(Comparator.comparingInt(SourceToken::tokens).reversed())
        .map(SourceToken::name)
        .toList();
  }

  private static String providerName(Profile profile) {
    return profile.provider() == null ? null : profile.provider().name();
  }

  private static String modelName(Profile profile) {
    return profile.provider() == null ? null : profile.provider().model();
  }

  private static int unitIndexContaining(List<HistoryUnit> units, int messageIndex) {
    if (messageIndex < 0) {
      return -1;
    }
    for (int i = 0; i < units.size(); i++) {
      HistoryUnit unit = units.get(i);
      if (messageIndex >= unit.startIndex() && messageIndex < unit.endIndex()) {
        return i;
      }
    }
    return -1;
  }

  /** {@code coveredUntilIndex} 之前最后一个完整单元的下一个下标（即已覆盖的单元数）。 */
  private static int unitIndexAtOrBefore(List<HistoryUnit> units, int coveredUntilIndex) {
    int count = 0;
    for (HistoryUnit unit : units) {
      if (unit.endIndex() <= coveredUntilIndex) {
        count++;
      } else {
        break;
      }
    }
    return count;
  }

  /**
   * 047：把给定的消息下标向下吸附到最近的完整历史单元边界。
   *
   * <p>索引 ≤ 0 返回 0（空覆盖）；落在某个单元中间时返回该单元的起点；恰好落在边界时原样返回。 摘要器只按单元累加，这里再兜一次实现返回非边界值的情形——否则落库的 {@code
   * covered_until_index} 会在下次读取时被 {@link #isValid} 判「不是完整单元边界」而失效。
   */
  private static int unitBoundaryAtOrBefore(List<HistoryUnit> units, int messageIndex) {
    if (messageIndex <= 0) {
      return 0;
    }
    for (HistoryUnit unit : units) {
      if (unit.startIndex() > messageIndex) {
        break;
      }
      if (unit.endIndex() == messageIndex) {
        return messageIndex;
      }
      if (messageIndex > unit.startIndex() && messageIndex < unit.endIndex()) {
        return unit.startIndex();
      }
    }
    return messageIndex;
  }

  private static int lastUserIndex(List<SessionMessage> messages) {
    for (int index = messages.size() - 1; index >= 0; index--) {
      if (messages.get(index).role() == MessageRole.USER) {
        return index;
      }
    }
    return -1;
  }

  /**
   * 取最近 {@code limit} 条消息，并保证当前轮的用户消息不被工具结果挤出窗口。
   *
   * <p>只有当前轮的工具调用多到把 USER 消息挤出窗口时才会额外补回一条：此时窗口内不会再包含更早的 USER（整轮只有开头一条），因此补回的就是当前任务，边界标记不会指错。
   */
  private static List<SessionMessage> historyFor(List<SessionMessage> messages, int limit) {
    List<SessionMessage> window = tail(messages, limit);
    if (window.isEmpty()) {
      return window;
    }
    int currentUser = lastUserIndex(messages);
    int windowStart = messages.size() - window.size();
    if (currentUser < 0 || currentUser >= windowStart) {
      return window;
    }
    List<SessionMessage> withCurrentUser = new ArrayList<>(window.size() + 1);
    withCurrentUser.add(messages.get(currentUser));
    withCurrentUser.addAll(window);
    return List.copyOf(withCurrentUser);
  }

  /** 没有用户消息时不标边界（返回 -1），避免把 assistant/tool 消息误标成任务起点。 */
  private static int currentTurnStart(List<SessionMessage> history) {
    for (int index = history.size() - 1; index >= 0; index--) {
      if (history.get(index).role() == MessageRole.USER) {
        return index;
      }
    }
    return -1;
  }

  /** 只保留最近 {@code limit} 条消息（总数不足则全取）；limit<=0 时按 0 处理。 */
  static List<SessionMessage> tail(List<SessionMessage> messages, int limit) {
    int size = messages.size();
    int from = Math.max(0, size - Math.max(0, limit));
    return List.copyOf(messages.subList(from, size));
  }

  static String render(SessionMessage message) {
    switch (message.role()) {
      case USER:
        return "User: " + text(message.content());
      case ASSISTANT:
        return renderAssistant(message);
      case TOOL:
        // 044：固定条数路径也剥离版本元信息（机读数据不占模型上下文）。
        return "Tool["
            + text(message.toolName())
            + "]: "
            + StaleReadNotice.stripMeta(text(message.content()));
      default:
        throw new IllegalStateException("未知的消息角色：" + message.role());
    }
  }

  private static String renderAssistant(SessionMessage message) {
    StringBuilder rendered = new StringBuilder("Assistant: ").append(text(message.content()));
    if (!message.toolCalls().isEmpty()) {
      String names =
          message.toolCalls().stream().map(ToolCallRequest::name).collect(Collectors.joining(", "));
      rendered.append(LINE_BREAK).append("(请求调用工具: ").append(names).append(")");
    }
    return rendered.toString();
  }

  private static String text(String value) {
    return (value == null) ? "" : value;
  }

  private static String safeMessage(String message) {
    if (message == null || message.isBlank()) {
      return "摘要调用失败";
    }
    String cleaned = message.replaceAll("[\r\n]", "_");
    return cleaned.length() > 1000 ? cleaned.substring(0, 1000) : cleaned;
  }

  private static String sha256(String content) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] hash = digest.digest(text(content).getBytes(StandardCharsets.UTF_8));
      StringBuilder hex = new StringBuilder(hash.length * 2);
      for (byte value : hash) {
        hex.append(Character.forDigit((value >> 4) & 0xF, 16));
        hex.append(Character.forDigit(value & 0xF, 16));
      }
      return hex.toString();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 不可用", e);
    }
  }

  /** 已渲染单元：拍平文本、结构化消息、估算 token、待提交引用与本次取舍诊断。 */
  private record RenderedUnit(
      String text,
      List<ChatMessage> messages,
      int tokens,
      List<PendingRef> pendingRefs,
      List<ContextDiagnostics.ContextDecision> decisions) {}

  /**
   * 采用的摘要段落、占用 token、已覆盖单元数、实际摘要记录与「未注入的覆盖区单元数」（049）。
   *
   * @param text 本轮实际注入的摘要段落；{@code null} 表示没有可注入的摘要段
   * @param tokens 摘要段的估算 token
   * @param coveredUnitCount 本轮<b>真的</b>由摘要承担的历史单元数——摘要段未注入时恒为 0（覆盖区改走历史路径）
   * @param applied 本轮采用的 ACTIVE 摘要记录（未采用时为 {@code null}）
   * @param notInjectedCoveredUnitCount 摘要未注入时，ACTIVE 摘要本应覆盖的单元数（供诊断标 {@code SUMMARY_NOT_INJECTED}）
   */
  private record AppliedSummary(
      String text,
      int tokens,
      int coveredUnitCount,
      SessionSummary applied,
      int notInjectedCoveredUnitCount) {

    private static final AppliedSummary NONE = new AppliedSummary(null, 0, 0, null, 0);
  }

  /**
   * 一次摘要再生成的结果。
   *
   * @param section 本轮实际采用的摘要段落（失败时为旧段落）
   * @param applied 已落库生效的摘要记录（失败/落库失败为 null）
   * @param coveredUnitCount 该摘要覆盖到的完整历史单元数
   * @param injected 本轮是否真的把新摘要注入上下文（false 时调用方须保持旧覆盖边界）
   */
  private record SummaryRegeneration(
      String section, SessionSummary applied, int coveredUnitCount, boolean injected) {}

  /** 可调整来源及其 token 占用。 */
  private record SourceToken(String name, int tokens) {}
}
