package com.sableos.core.profile;

import com.sableos.core.memory.MemoryExtractionConfig;
import java.util.List;
import java.util.Set;

/**
 * 一个 Agent 的完整运行声明：由 {@code AgentLoader} 从 {@code .sableos/agents/<name>/AGENT.md} 的 frontmatter
 * 派生（技术方案 §8.2；字段集不含 skills / notify_channels）。
 *
 * <p>本节只承载与校验本节消费的字段（name / provider / settings），其余字段解析后随对应能力节消费。
 *
 * @param name Agent 名（必须与目录名一致）
 * @param description Agent 简述
 * @param identity Agent 身份（展示名 + 主提示词）
 * @param provider 本次运行使用的 provider 与模型
 * @param tools 工具名列表（20 节起消费）
 * @param mcpServers MCP server 名列表（20 节起消费）
 * @param channels 渠道名列表（18/26 节起消费）
 * @param schedules 定时任务声明（25 节起消费）
 * @param bootstrap Bootstrap 文件名列表（17 节起消费）
 * @param settings 运行参数（含默认值，恒非 null）
 * @param toolDiscovery 按需工具发现配置（021，缺省 DISABLED，既有行为不变）
 * @param delegation 受控子 Agent 委派配置（023，缺省 DISABLED，既有行为不变）
 * @param memoryExtraction 自动记忆候选提取配置（027，缺省 DISABLED，既有行为不变）
 * @param repeatedFailure 只读工具连续重复失败提前收尾配置（035，缺省 DISABLED，既有行为不变）
 * @param knowledgeBases 可选的知识库绑定 ID 列表（063，缺省空集；仅允许引用已存在知识库）
 */
public record Profile(
    String name,
    String description,
    Identity identity,
    ProviderRef provider,
    List<String> tools,
    List<String> mcpServers,
    List<String> channels,
    List<ScheduleConfig> schedules,
    List<String> bootstrap,
    Settings settings,
    ToolDiscoveryConfig toolDiscovery,
    DelegationConfig delegation,
    MemoryExtractionConfig memoryExtraction,
    RepeatedFailureConfig repeatedFailure,
    List<String> knowledgeBases) {

  public Profile {
    // 内联 List.copyOf：SpotBugs 经 helper 间接调用无法识别不可变包装（EI_EXPOSE_REP），勿改回抽方法
    tools = (tools == null) ? List.of() : List.copyOf(tools);
    mcpServers = (mcpServers == null) ? List.of() : List.copyOf(mcpServers);
    channels = (channels == null) ? List.of() : List.copyOf(channels);
    schedules = (schedules == null) ? List.of() : List.copyOf(schedules);
    bootstrap = (bootstrap == null) ? List.of() : List.copyOf(bootstrap);
    settings = (settings == null) ? new Settings(null, null) : settings;
    toolDiscovery = (toolDiscovery == null) ? ToolDiscoveryConfig.DISABLED : toolDiscovery;
    delegation = (delegation == null) ? DelegationConfig.DISABLED : delegation;
    memoryExtraction =
        (memoryExtraction == null) ? MemoryExtractionConfig.disabled() : memoryExtraction;
    repeatedFailure = (repeatedFailure == null) ? RepeatedFailureConfig.DISABLED : repeatedFailure;
    knowledgeBases = (knowledgeBases == null) ? List.of() : List.copyOf(knowledgeBases);
  }

  /** 063 前既有 14 参构造：知识库绑定默认空集。 */
  public Profile(
      String name,
      String description,
      Identity identity,
      ProviderRef provider,
      List<String> tools,
      List<String> mcpServers,
      List<String> channels,
      List<ScheduleConfig> schedules,
      List<String> bootstrap,
      Settings settings,
      ToolDiscoveryConfig toolDiscovery,
      DelegationConfig delegation,
      MemoryExtractionConfig memoryExtraction,
      RepeatedFailureConfig repeatedFailure) {
    this(
        name,
        description,
        identity,
        provider,
        tools,
        mcpServers,
        channels,
        schedules,
        bootstrap,
        settings,
        toolDiscovery,
        delegation,
        memoryExtraction,
        repeatedFailure,
        List.of());
  }

  /** 021 前既有 10 参构造：发现、委派与记忆提取默认关闭。 */
  public Profile(
      String name,
      String description,
      Identity identity,
      ProviderRef provider,
      List<String> tools,
      List<String> mcpServers,
      List<String> channels,
      List<ScheduleConfig> schedules,
      List<String> bootstrap,
      Settings settings) {
    this(
        name,
        description,
        identity,
        provider,
        tools,
        mcpServers,
        channels,
        schedules,
        bootstrap,
        settings,
        ToolDiscoveryConfig.DISABLED);
  }

  /** 023 前既有 11 参构造：委派与记忆提取默认关闭。 */
  public Profile(
      String name,
      String description,
      Identity identity,
      ProviderRef provider,
      List<String> tools,
      List<String> mcpServers,
      List<String> channels,
      List<ScheduleConfig> schedules,
      List<String> bootstrap,
      Settings settings,
      ToolDiscoveryConfig toolDiscovery) {
    this(
        name,
        description,
        identity,
        provider,
        tools,
        mcpServers,
        channels,
        schedules,
        bootstrap,
        settings,
        toolDiscovery,
        DelegationConfig.DISABLED);
  }

  /** 027 前既有 12 参构造：记忆提取默认关闭。 */
  public Profile(
      String name,
      String description,
      Identity identity,
      ProviderRef provider,
      List<String> tools,
      List<String> mcpServers,
      List<String> channels,
      List<ScheduleConfig> schedules,
      List<String> bootstrap,
      Settings settings,
      ToolDiscoveryConfig toolDiscovery,
      DelegationConfig delegation) {
    this(
        name,
        description,
        identity,
        provider,
        tools,
        mcpServers,
        channels,
        schedules,
        bootstrap,
        settings,
        toolDiscovery,
        delegation,
        MemoryExtractionConfig.disabled());
  }

  /** 035 前既有 13 参构造：重复失败提前收尾默认关闭。 */
  public Profile(
      String name,
      String description,
      Identity identity,
      ProviderRef provider,
      List<String> tools,
      List<String> mcpServers,
      List<String> channels,
      List<ScheduleConfig> schedules,
      List<String> bootstrap,
      Settings settings,
      ToolDiscoveryConfig toolDiscovery,
      DelegationConfig delegation,
      MemoryExtractionConfig memoryExtraction) {
    this(
        name,
        description,
        identity,
        provider,
        tools,
        mcpServers,
        channels,
        schedules,
        bootstrap,
        settings,
        toolDiscovery,
        delegation,
        memoryExtraction,
        RepeatedFailureConfig.DISABLED);
  }

  /**
   * 连续重复失败提前收尾配置（035 FR-009 ~ FR-013）：严格 opt-in，缺省关闭时 {@link com.sableos.core.react.ReActLoop}
   * 的循环行为与 035 之前完全一致。
   *
   * <p>判据是「同一只读工具 + 等价参数指纹 + 同一种失败类别」的<b>连续</b>次数；任何一次参数变化、工具变化或成功都会让
   * 计数清零（FR-011）。计数只存在于单次运行的循环实例内，并发运行互不影响（FR-012）。
   *
   * @param enabled 是否启用提前收尾（缺省 false）
   * @param threshold 连续重复失败达到该次数即停止运行（必须 ≥ 2，否则一次失败就会终止，正常回查会被误判）
   */
  public record RepeatedFailureConfig(boolean enabled, int threshold) {

    /** 阈值默认值：3 次连续同一失败足以说明模型在原地打转，又给正常回查留出余量。 */
    public static final int DEFAULT_THRESHOLD = 3;

    /** 阈值合法下界：1 会把「第一次失败」直接判停，正常回查被误伤。 */
    public static final int MIN_THRESHOLD = 2;

    /** 默认关闭。 */
    public static final RepeatedFailureConfig DISABLED =
        new RepeatedFailureConfig(false, DEFAULT_THRESHOLD);

    public RepeatedFailureConfig {
      if (threshold < MIN_THRESHOLD) {
        throw new IllegalArgumentException("repeated_failure.threshold 必须 ≥ " + MIN_THRESHOLD);
      }
    }
  }

  /**
   * 当前 Agent 声明的全部直接工具（021）：未启用发现时等于 {@code tools}；启用时并入延迟目录与内置 {@code
   * discover_tools}。顺序稳定（常用在前、延迟按声明序），不重复。
   */
  public List<String> allDeclaredTools() {
    if (!toolDiscovery.enabled()) {
      return tools;
    }
    java.util.LinkedHashSet<String> declared = new java.util.LinkedHashSet<>(tools);
    declared.add(TOOL_DISCOVERY_TOOL);
    declared.addAll(toolDiscovery.deferredTools());
    return List.copyOf(declared);
  }

  /** 021：内置按需发现工具名（契约固定，全仓库只此一处字面量）。 */
  public static final String TOOL_DISCOVERY_TOOL = "discover_tools";

  /** 023：内置派工工具名（契约固定，全仓库只此一处字面量）。 */
  public static final String TOOL_DELEGATE_TASK = "delegate_task";

  /** 023：内置工单查询工具名（契约固定，全仓库只此一处字面量）。 */
  public static final String TOOL_QUERY_WORK_ORDER = "query_work_order";

  /** Agent 身份：展示用名与主提示词。 */
  public record Identity(String agentName, String prompt) {}

  /** provider 与模型选择：name 引用实例清单，model 决定调用落点（换模型只改这里）。 */
  public record ProviderRef(String name, String model, Double temperature) {}

  /** 定时任务声明（25 节起消费）。 */
  public record ScheduleConfig(String id, String cron, String zone, String message) {}

  /**
   * 按需工具发现配置（021）：严格 opt-in，缺省关闭时既有 Agent 的工具顺序与可见性完全不变。
   *
   * @param enabled 是否启用按需发现
   * @param deferredTools 延迟目录（仅 enabled 时生效，保持声明顺序）
   */
  public record ToolDiscoveryConfig(boolean enabled, List<String> deferredTools) {

    /** 默认关闭。 */
    public static final ToolDiscoveryConfig DISABLED = new ToolDiscoveryConfig(false, List.of());

    public ToolDiscoveryConfig {
      deferredTools = (deferredTools == null) ? List.of() : List.copyOf(deferredTools);
    }

    /** 启用发现并给出延迟目录。 */
    public static ToolDiscoveryConfig enabled(List<String> deferredTools) {
      return new ToolDiscoveryConfig(true, deferredTools);
    }
  }

  /**
   * 受控子 Agent 委派配置（023）：严格 opt-in，缺省关闭时既有 Agent 的工具顺序、可见性与执行权完全不变。
   *
   * <p>{@code delegatableTools} 与 {@link #tools()} 在内存模型与运行期 {@code ToolGrant} 中完全独立：前者只进入 {@code
   * delegatableTools}（委派上限），永不并入直调；父能直调某工具不代表有权把它委派给子运行。
   *
   * @param enabled 是否具备派工权（必须显式开启）
   * @param maxWorkOrders 可选：进一步收窄单父运行工单上限（最终取 min(全局配额, 本值)）
   * @param allowInteraction 是否允许同步子运行经父会话发起 022 提问 / 审批
   * @param delegatableTools 父方获准委派给同 Agent 子运行的工具集合
   * @param allowedTargets 跨业务 Agent 委派规则（仅在 {@code cross-agent-enabled=true} 时生效）
   */
  public record DelegationConfig(
      boolean enabled,
      Integer maxWorkOrders,
      boolean allowInteraction,
      Set<String> delegatableTools,
      List<DelegationTargetRule> allowedTargets) {

    /** 默认关闭。 */
    public static final DelegationConfig DISABLED =
        new DelegationConfig(false, null, false, Set.of(), List.of());

    public DelegationConfig {
      delegatableTools = (delegatableTools == null) ? Set.of() : Set.copyOf(delegatableTools);
      allowedTargets = (allowedTargets == null) ? List.of() : List.copyOf(allowedTargets);
    }

    /** 按目标名取规则；未登记返回 null。 */
    public DelegationTargetRule ruleFor(String targetProfileName) {
      if (targetProfileName == null) {
        return null;
      }
      for (DelegationTargetRule rule : allowedTargets) {
        if (targetProfileName.equals(rule.targetProfileName())) {
          return rule;
        }
      }
      return null;
    }
  }

  /**
   * 跨业务 Agent 委派规则（023）：显式授权目标、最小可传递数据字段与允许委派工具集。
   *
   * @param targetProfileName 目标 Agent 名
   * @param allowedTools 允许委派给该目标的工具
   * @param allowedDataFields 允许透传的任务数据字段白名单
   */
  public record DelegationTargetRule(
      String targetProfileName, Set<String> allowedTools, Set<String> allowedDataFields) {

    public DelegationTargetRule {
      allowedTools = (allowedTools == null) ? Set.of() : Set.copyOf(allowedTools);
      allowedDataFields = (allowedDataFields == null) ? Set.of() : Set.copyOf(allowedDataFields);
    }
  }

  /** 运行参数：迭代上限与历史轮数截断（17 节消费），缺省取默认值。 */
  public record Settings(Integer maxIterations, Integer maxHistoryTurns) {

    /** 迭代上限默认值（脚手架写 frontmatter 时也取这一处，避免两处常量漂移）。 */
    public static final int DEFAULT_MAX_ITERATIONS = 10;

    /** 历史轮数默认值。 */
    public static final int DEFAULT_MAX_HISTORY_TURNS = 20;

    public Settings {
      if (maxIterations == null) {
        maxIterations = DEFAULT_MAX_ITERATIONS;
      }
      if (maxHistoryTurns == null) {
        maxHistoryTurns = DEFAULT_MAX_HISTORY_TURNS;
      }
    }
  }
}
