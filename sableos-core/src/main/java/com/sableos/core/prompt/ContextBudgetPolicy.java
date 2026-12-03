package com.sableos.core.prompt;

import java.time.Duration;
import java.util.Map;
import java.util.Objects;

/**
 * 上下文预算策略（不可变，契约见 specs/019-context-budget/contracts/context-budget-core.md §1.1）。
 *
 * <p>把「绝不丢弃的必需段」与「可编排 / 可裁剪的柔性段」用数学边界隔开：每次请求前验证 {@code 必需输入 + 预留输出 <= 模型窗口}
 * 都能被机械复核（FR-001、FR-004）。默认值偏保守（宁高勿低），部署者按模型实际能力显式覆盖。
 *
 * @param defaultWindowTokens 未知或未声明模型的保守默认上下文窗口（{@code >= 256}，默认 8192）
 * @param reserveOutputTokens 默认预留输出 token（{@code >= 1}，默认 1024）
 * @param maxOutputReserveRatio 预留输出占模型窗口的最大比例（{@code (0, 0.8]}，默认 0.25）
 * @param safetyMarginRatio 已知模型估算安全余量倍率（{@code >= 1.0}，默认 1.10）
 * @param unknownModelSafetyMultiplier 未知模型额外保守倍率（{@code >= 1.0}，默认 1.20）
 * @param perToolResultMaxTokens 单条工具结果直接内联进上下文的上限（{@code >= 64}，默认 1024）
 * @param perToolResultMaxShare 单条工具结果最多占用可编排预算 F 的比例（{@code (0, 1.0]}，默认 0.40）
 * @param snippetHeadChars 超预算工具结果受控片段的头部保留字符数（{@code >= 64}，默认 400）
 * @param snippetTailChars 超预算工具结果受控片段的尾部保留字符数（{@code >= 0}，默认 200）
 * @param refCacheTtl 派生缓存 TTL（可空表示跟随 034 默认保留策略，默认 24h）
 * @param summaryEnabled 是否启用会话摘要（Phase 2 默认 true）
 * @param summaryTriggerRatio 未覆盖历史占可编排预算 F 达到该比例时触发摘要（{@code (0, 1.0]}，默认 0.70）
 * @param minUnitsToSummarize 触发摘要所需的最小未覆盖历史单元数（{@code >= 2}，默认 4）
 * @param keepRecentUnits 摘要后保留原样的最近历史单元数（{@code >= 1}，默认 2）
 * @param summaryMaxTokens 单次摘要目标最大 token（{@code >= 64}，默认 512）
 * @param modelWindows 按模型名显式覆盖的上下文窗口映射（model → {@link ModelWindowOverride}）
 */
public record ContextBudgetPolicy(
    int defaultWindowTokens,
    int reserveOutputTokens,
    double maxOutputReserveRatio,
    double safetyMarginRatio,
    double unknownModelSafetyMultiplier,
    int perToolResultMaxTokens,
    double perToolResultMaxShare,
    int snippetHeadChars,
    int snippetTailChars,
    Duration refCacheTtl,
    boolean summaryEnabled,
    double summaryTriggerRatio,
    int minUnitsToSummarize,
    int keepRecentUnits,
    int summaryMaxTokens,
    Map<String, ModelWindowOverride> modelWindows) {

  /** 契约默认值（与 application.yaml 的 {@code sableos.context.*} 默认一致）。 */
  public static final int DEFAULT_WINDOW_TOKENS = 8192;

  /** 默认预留输出。 */
  public static final int DEFAULT_RESERVE_OUTPUT_TOKENS = 1024;

  /** 默认缓存保留时长。 */
  public static final Duration DEFAULT_REF_CACHE_TTL = Duration.ofHours(24);

  /** 默认窗口下限。 */
  static final int MIN_WINDOW_TOKENS = 256;

  /** 预留输出比例上限。 */
  public static final double MAX_OUTPUT_RESERVE_RATIO_LIMIT = 0.8;

  /** 单条工具结果内联 token 下限。 */
  static final int MIN_PER_TOOL_RESULT_TOKENS = 64;

  /** 受控片段头部字符数下限。 */
  static final int MIN_SNIPPET_HEAD_CHARS = 64;

  /** 触发摘要所需最小单元数下限。 */
  static final int MIN_UNITS_TO_SUMMARIZE = 2;

  /** 摘要目标 token 下限。 */
  static final int MIN_SUMMARY_MAX_TOKENS = 64;

  /** 单模型覆盖项。 */
  public record ModelWindowOverride(
      int contextWindowTokens, Integer reserveOutputTokens, Double safetyMarginRatio) {}

  public ContextBudgetPolicy {
    if (defaultWindowTokens < MIN_WINDOW_TOKENS) {
      throw new IllegalArgumentException("defaultWindowTokens 不能小于 " + MIN_WINDOW_TOKENS);
    }
    if (reserveOutputTokens < 1) {
      throw new IllegalArgumentException("reserveOutputTokens 不能小于 1");
    }
    if (maxOutputReserveRatio <= 0 || maxOutputReserveRatio > MAX_OUTPUT_RESERVE_RATIO_LIMIT) {
      throw new IllegalArgumentException(
          "maxOutputReserveRatio 必须在 (0, " + MAX_OUTPUT_RESERVE_RATIO_LIMIT + "] 内");
    }
    if (safetyMarginRatio < 1.0) {
      throw new IllegalArgumentException("safetyMarginRatio 不能小于 1.0");
    }
    if (unknownModelSafetyMultiplier < 1.0) {
      throw new IllegalArgumentException("unknownModelSafetyMultiplier 不能小于 1.0");
    }
    if (perToolResultMaxTokens < MIN_PER_TOOL_RESULT_TOKENS) {
      throw new IllegalArgumentException(
          "perToolResultMaxTokens 不能小于 " + MIN_PER_TOOL_RESULT_TOKENS);
    }
    if (perToolResultMaxShare <= 0 || perToolResultMaxShare > 1.0) {
      throw new IllegalArgumentException("perToolResultMaxShare 必须在 (0, 1.0] 内");
    }
    if (snippetHeadChars < MIN_SNIPPET_HEAD_CHARS) {
      throw new IllegalArgumentException("snippetHeadChars 不能小于 " + MIN_SNIPPET_HEAD_CHARS);
    }
    if (snippetTailChars < 0) {
      throw new IllegalArgumentException("snippetTailChars 不能小于 0");
    }
    if (summaryTriggerRatio <= 0 || summaryTriggerRatio > 1.0) {
      throw new IllegalArgumentException("summaryTriggerRatio 必须在 (0, 1.0] 内");
    }
    if (minUnitsToSummarize < MIN_UNITS_TO_SUMMARIZE) {
      throw new IllegalArgumentException("minUnitsToSummarize 不能小于 " + MIN_UNITS_TO_SUMMARIZE);
    }
    if (keepRecentUnits < 1) {
      throw new IllegalArgumentException("keepRecentUnits 不能小于 1");
    }
    if (summaryMaxTokens < MIN_SUMMARY_MAX_TOKENS) {
      throw new IllegalArgumentException("summaryMaxTokens 不能小于 " + MIN_SUMMARY_MAX_TOKENS);
    }
    refCacheTtl = refCacheTtl == null ? DEFAULT_REF_CACHE_TTL : refCacheTtl;
    modelWindows = modelWindows == null ? Map.of() : Map.copyOf(modelWindows);
  }

  /** 全默认策略：8192 窗口、1024 预留、摘要开启。 */
  public static ContextBudgetPolicy defaults() {
    return new ContextBudgetPolicy(
        DEFAULT_WINDOW_TOKENS,
        DEFAULT_RESERVE_OUTPUT_TOKENS,
        0.25,
        1.10,
        1.20,
        1024,
        0.40,
        400,
        200,
        DEFAULT_REF_CACHE_TTL,
        true,
        0.70,
        4,
        2,
        512,
        Map.of());
  }

  /** 关闭摘要的策略（Phase 1 单测与只做预算的装配用）。 */
  public static ContextBudgetPolicy budgetOnly() {
    ContextBudgetPolicy defaults = defaults();
    return new ContextBudgetPolicy(
        defaults.defaultWindowTokens(),
        defaults.reserveOutputTokens(),
        defaults.maxOutputReserveRatio(),
        defaults.safetyMarginRatio(),
        defaults.unknownModelSafetyMultiplier(),
        defaults.perToolResultMaxTokens(),
        defaults.perToolResultMaxShare(),
        defaults.snippetHeadChars(),
        defaults.snippetTailChars(),
        defaults.refCacheTtl(),
        false,
        defaults.summaryTriggerRatio(),
        defaults.minUnitsToSummarize(),
        defaults.keepRecentUnits(),
        defaults.summaryMaxTokens(),
        defaults.modelWindows());
  }

  /**
   * 解析某个模型实际生效的窗口大小与预留输出。
   *
   * @param providerName provider 名（仅用于可读错误，不参与匹配）
   * @param modelName 模型名；精确匹配 {@link #modelWindows()} 的键
   * @return 该模型的窗口配置
   */
  public EffectiveWindow effectiveWindow(String providerName, String modelName) {
    ModelWindowOverride override =
        modelName == null ? null : modelWindows.get(Objects.requireNonNullElse(modelName, ""));
    int window = override == null ? defaultWindowTokens : override.contextWindowTokens();
    if (window < 1) {
      window = defaultWindowTokens;
    }
    int reserve =
        override != null && override.reserveOutputTokens() != null
            ? override.reserveOutputTokens()
            : reserveOutputTokens;
    double margin =
        override != null && override.safetyMarginRatio() != null
            ? override.safetyMarginRatio()
            : safetyMarginRatio;
    int cappedReserve =
        Math.max(1, Math.min(reserve, (int) Math.floor(window * maxOutputReserveRatio)));
    int available = window - cappedReserve;
    return new EffectiveWindow(window, cappedReserve, available, margin, override != null);
  }

  /**
   * 一个模型实际生效的窗口配置。
   *
   * @param windowTokens 总窗口
   * @param reservedOutputTokens 预留输出（已被比例上限钳过）
   * @param availableInputTokens 可用输入上限 {@code W - R}（可能为负，调用方必须先判）
   * @param safetyMarginRatio 安全余量倍率
   * @param modelDeclared 是否来自显式模型声明（{@code sableos.context.models}）
   */
  public record EffectiveWindow(
      int windowTokens,
      int reservedOutputTokens,
      int availableInputTokens,
      double safetyMarginRatio,
      boolean modelDeclared) {}
}
