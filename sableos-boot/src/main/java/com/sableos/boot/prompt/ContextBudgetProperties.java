package com.sableos.boot.prompt;

import com.sableos.core.prompt.ContextBudgetPolicy;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 上下文预算配置（{@code sableos.context.*}，契约见 specs/019-context-budget/contracts/tool-ref-api.md §4）。
 *
 * <p>启动期即做范围校验（fail-fast）：非法值绝不静默回落未知默认值，否则模型窗口一旦被配错，症状会延迟到某次长对话才暴露。 {@link #toPolicy()} 把嵌套配置折成
 * core 的不可变 {@link ContextBudgetPolicy}。
 */
@ConfigurationProperties(prefix = "sableos.context")
@edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
    value = "EI_EXPOSE_REP",
    justification =
        "确认误报：构造器已把 models 折成 Collections.unmodifiableMap(new LinkedHashMap<>(models))，"
            + "对外返回的是只读快照（Spring Boot 配置绑定本就需要读访问器）。"
            + "撤销条件：改为直接保存并返回可变的入参 Map。")
public record ContextBudgetProperties(
    @DefaultValue("8192") @Min(256) int defaultWindowTokens,
    @DefaultValue("1024") @Min(1) int reserveOutputTokens,
    @DefaultValue("0.25") @DecimalMin("0.000001") double maxOutputReserveRatio,
    @DefaultValue("1.10") @DecimalMin("1.0") double safetyMarginRatio,
    @DefaultValue("1.20") @DecimalMin("1.0") double unknownModelSafetyMultiplier,
    @DefaultValue ToolResult toolResult,
    @DefaultValue Summary summary,
    @DefaultValue Map<String, ModelWindow> models,
    @DefaultValue RuleFiles rules,
    @DefaultValue BootstrapFiles bootstrap,
    @DefaultValue Diagnostics diagnostics) {

  public ContextBudgetProperties {
    toolResult = toolResult == null ? new ToolResult(null, null, null, null, null) : toolResult;
    summary = summary == null ? Summary.defaults() : summary;
    models =
        models == null
            ? Map.of()
            : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(models));
    rules = rules == null ? new RuleFiles(null) : rules;
    bootstrap = bootstrap == null ? new BootstrapFiles(List.of()) : bootstrap;
    diagnostics = diagnostics == null ? Diagnostics.defaults() : diagnostics;
  }

  /**
   * 047：上下文取舍诊断（{@code sableos.context.diagnostics.*}）。
   *
   * <p><b>默认关闭</b>：关闭时正常路径不记录任何逐条原因，读端点返回 404（视为「本次运行没有诊断」）。开启后按 {@code runId} 在进程内 暂存最近 {@code
   * max-runs} 次运行、每次最多 {@code max-turns-per-run} 条请求的诊断；<b>不落库</b>，因此没有新的 Flyway 迁移。
   *
   * <p>诊断只存编号、估算与原因，绝不复制工具原文或提示词正文。
   *
   * @param enabled 是否收集（默认 false）
   * @param maxRuns 进程内最多保留的运行数（默认 64，{@code >= 1}）
   * @param maxTurnsPerRun 每个运行最多保留的请求诊断数（默认 32，{@code >= 1}）
   */
  public record Diagnostics(
      @DefaultValue("false") boolean enabled,
      @DefaultValue("64") @Min(1) int maxRuns,
      @DefaultValue("32") @Min(1) int maxTurnsPerRun) {

    static Diagnostics defaults() {
      return new Diagnostics(false, 64, 32);
    }
  }

  /**
   * 046：系统消息规则文件的单文件字节上限（{@code sableos.context.rules.max-file-bytes}）。
   *
   * <p>作用于 {@code ContextLoader} 读入的 {@code AGENT.md} 正文来源文件与每个 bootstrap 文件；超限即停止本次规则组装，
   * 不向模型发送截断后的半份规则。按<b>字节</b>计（中文等多字节字符按其 UTF-8 字节数）。
   *
   * <p>默认 1 MiB：远高于正常规则文件（通常几 KiB 到几十 KiB），不会破坏既有工作区；同时挡住误把整本手册塞进 {@code AGENT.md}
   * 的情形。非正值在启动期快速失败，不静默回落。
   *
   * @param maxFileBytes 单文件字节上限
   */
  public record RuleFiles(@DefaultValue("1048576") Integer maxFileBytes) {

    /** 单文件字节上限的默认值（1 MiB）。 */
    public static final int DEFAULT_MAX_FILE_BYTES = 1024 * 1024;

    public RuleFiles {
      if (maxFileBytes == null) {
        maxFileBytes = DEFAULT_MAX_FILE_BYTES;
      }
      // 解包装成原始 int 再判定：Integer 用 == 比较会被 PMD WrapperTypeEqualityRule 判违规，
      // 而这里本就只关心数值大小，用原始类型最直白。
      int limit = maxFileBytes;
      if (limit <= 0) {
        throw new IllegalArgumentException(
            "sableos.context.rules.max-file-bytes 必须为正数，实际为 " + limit);
      }
      if (limit >= Integer.MAX_VALUE) {
        // 读取侧按「上限 + 1」探测越界，上限取 Integer.MAX_VALUE 会让探测溢出。
        throw new IllegalArgumentException(
            "sableos.context.rules.max-file-bytes 必须小于 " + Integer.MAX_VALUE);
      }
    }
  }

  /**
   * 046：工作区级 bootstrap 默认清单（{@code sableos.context.bootstrap.defaults}）。
   *
   * <p>定位根与 {@code Profile.bootstrap()} 相同（{@code sableos.root}，即工作区根），可写工作区内子目录相对路径。 加载顺序为「默认清单 →
   * Agent 自己的 bootstrap」，按规范化相对路径去重，同一文件只加载一次。默认空列表 = 与 046 之前逐字节一致；由工作区显式启用。
   *
   * @param defaults 默认启动文件相对路径列表（按配置顺序）
   */
  public record BootstrapFiles(@DefaultValue List<String> defaults) {

    public BootstrapFiles {
      defaults = defaults == null ? List.of() : List.copyOf(defaults);
    }
  }

  /** 单条工具结果额度与片段形状。 */
  public record ToolResult(
      @DefaultValue("1024") @Min(64) Integer maxInlineTokens,
      @DefaultValue("0.40") @DecimalMin("0.000001") Double maxFlexibleShare,
      @DefaultValue("400") @Min(64) Integer snippetHeadChars,
      @DefaultValue("200") @Min(0) Integer snippetTailChars,
      @DefaultValue("24h") Duration cacheTtl) {

    public ToolResult {
      if (maxInlineTokens == null) {
        maxInlineTokens = 1024;
      }
      if (maxFlexibleShare == null) {
        maxFlexibleShare = 0.40;
      }
      if (snippetHeadChars == null) {
        snippetHeadChars = 400;
      }
      if (snippetTailChars == null) {
        snippetTailChars = 200;
      }
      if (cacheTtl == null) {
        cacheTtl = Duration.ofHours(24);
      }
    }
  }

  /** 会话摘要配置。 */
  public record Summary(
      @DefaultValue("true") boolean enabled,
      @DefaultValue("0.70") @DecimalMin("0.000001") double triggerRatio,
      @DefaultValue("4") @Min(2) int minUnitsToSummarize,
      @DefaultValue("2") @Min(1) int keepRecentUnits,
      @DefaultValue("512") @Min(64) int maxSummaryTokens,
      @DefaultValue("") String provider,
      @DefaultValue("") String model) {

    static Summary defaults() {
      return new Summary(true, 0.70, 4, 2, 512, "", "");
    }
  }

  /** 单模型窗口覆盖。 */
  public record ModelWindow(
      @NotNull int contextWindowTokens, Integer reserveOutputTokens, Double safetyMarginRatio) {}

  /**
   * 折算为 core 策略，并做跨字段校验（{@code summary.provider} 与 {@code summary.model} 要么同时留空、要么同时非空）。
   *
   * @return 不可变预算策略
   */
  public ContextBudgetPolicy toPolicy() {
    boolean providerBlank = summary.provider() == null || summary.provider().isBlank();
    boolean modelBlank = summary.model() == null || summary.model().isBlank();
    if (providerBlank != modelBlank) {
      throw new IllegalStateException(
          "sableos.context.summary.provider 与 summary.model 必须同时留空（复用当前 Agent 配置）或同时非空");
    }
    if (maxOutputReserveRatio <= 0
        || maxOutputReserveRatio > ContextBudgetPolicy.MAX_OUTPUT_RESERVE_RATIO_LIMIT) {
      throw new IllegalStateException(
          "sableos.context.max-output-reserve-ratio 必须在 (0, "
              + ContextBudgetPolicy.MAX_OUTPUT_RESERVE_RATIO_LIMIT
              + "] 内");
    }
    Map<String, ContextBudgetPolicy.ModelWindowOverride> overrides = new LinkedHashMap<>();
    models.forEach(
        (name, window) ->
            overrides.put(
                name,
                new ContextBudgetPolicy.ModelWindowOverride(
                    window.contextWindowTokens(),
                    window.reserveOutputTokens(),
                    window.safetyMarginRatio())));
    return new ContextBudgetPolicy(
        defaultWindowTokens,
        reserveOutputTokens,
        maxOutputReserveRatio,
        safetyMarginRatio,
        unknownModelSafetyMultiplier,
        toolResult.maxInlineTokens(),
        toolResult.maxFlexibleShare(),
        toolResult.snippetHeadChars(),
        toolResult.snippetTailChars(),
        toolResult.cacheTtl(),
        summary.enabled(),
        summary.triggerRatio(),
        summary.minUnitsToSummarize(),
        summary.keepRecentUnits(),
        summary.maxSummaryTokens(),
        overrides);
  }

  /** 摘要专用的显式 provider（空白 = 复用当前 Agent）。 */
  public String summaryProvider() {
    return summary.provider() == null ? "" : summary.provider().trim();
  }

  /** 摘要专用的显式 model（空白 = 复用当前 Agent）。 */
  public String summaryModel() {
    return summary.model() == null ? "" : summary.model().trim();
  }

  /** 046：单文件字节上限（恒为正）。 */
  public int maxRuleFileBytes() {
    return rules.maxFileBytes();
  }

  /** 046：工作区级 bootstrap 默认清单（不可变、按配置顺序）。 */
  public List<String> bootstrapDefaults() {
    return bootstrap.defaults();
  }

  /** 047：是否收集上下文取舍诊断。 */
  public boolean diagnosticsEnabled() {
    return diagnostics.enabled();
  }

  /** 047：诊断最多保留的运行数。 */
  public int diagnosticsMaxRuns() {
    return diagnostics.maxRuns();
  }

  /** 047：诊断每个运行最多保留的请求数。 */
  public int diagnosticsMaxTurnsPerRun() {
    return diagnostics.maxTurnsPerRun();
  }
}
