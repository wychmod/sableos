package com.sableos.boot.prompt;

import com.sableos.core.prompt.ContextBudgetPolicy;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.LinkedHashMap;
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
    @DefaultValue Map<String, ModelWindow> models) {

  public ContextBudgetProperties {
    toolResult = toolResult == null ? new ToolResult(null, null, null, null, null) : toolResult;
    summary = summary == null ? Summary.defaults() : summary;
    models =
        models == null
            ? Map.of()
            : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(models));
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
}
