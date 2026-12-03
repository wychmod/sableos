package com.sableos.core.prompt;

import com.sableos.core.tool.SableTool;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 默认 {@link TokenEstimator}（research D-02）：纯内存启发式 + 真实用量 EMA 校准。
 *
 * <p><b>基础启发式（宁高勿低）</b>：按字符类别分别估算——ASCII 字母与数字按 {@code ceil(n / 3.5)}、CJK 汉字与其他非 ASCII 字符按 {@code
 * ceil(n / 1.5)}、空白与标点按 {@code ceil(n / 3.0)}；单条消息另有固定结构开销。
 *
 * <p><b>安全倍率</b>：已知模型乘 {@link ContextBudgetPolicy#safetyMarginRatio()}；未知模型（既无显式窗口声明也未收到过校准）再叠加
 * {@link ContextBudgetPolicy#unknownModelSafetyMultiplier()}，并沿用保守默认窗口。
 *
 * <p><b>在线校准</b>：按 {@code (provider, model)} 键，用 Provider 返回的 {@code promptTokens} 与本次原始启发式估算之比做
 * EMA（{@code alpha = 0.30}），结果钳位在 {@code [0.85, 3.00]}。校准状态用 {@link ConcurrentHashMap#compute}
 * 原子更新， 不使用阻塞 {@code synchronized}（JDK 21 虚拟线程约束）。
 *
 * <p>本类不持有 {@link ContextBudgetPolicy} 的可变状态：策略在构造时固定，运行期只读。
 */
public final class CalibratingTokenEstimator implements TokenEstimator {

  /** ASCII 字母与数字的每 token 字符数（偏保守）。 */
  static final double ASCII_CHARS_PER_TOKEN = 3.5;

  /** CJK 及其他非 ASCII 字符的每 token 字符数。 */
  static final double NON_ASCII_CHARS_PER_TOKEN = 1.5;

  /** 空白与标点的每 token 字符数。 */
  static final double SYMBOL_CHARS_PER_TOKEN = 3.0;

  /** 单条消息的固定结构开销（角色前缀、分隔符等）。 */
  static final int MESSAGE_OVERHEAD_TOKENS = 6;

  /** EMA 平滑系数。 */
  static final double EMA_ALPHA = 0.30;

  /** 校准系数下界：真实用量明显低于估算时，不无限下调（防止一次异常返回值污染后续预算）。 */
  static final double MIN_FACTOR = 0.85;

  /** 校准系数上界。 */
  static final double MAX_FACTOR = 3.00;

  private static final int ASCII_MAX = 0x7F;
  private static final int SPACE = 0x20;
  private static final int DEL = 0x7F;

  private final ContextBudgetPolicy policy;
  private final ConcurrentMap<ModelKey, Double> factors = new ConcurrentHashMap<>();

  public CalibratingTokenEstimator(ContextBudgetPolicy policy) {
    this.policy = Objects.requireNonNull(policy, "policy 不能为空");
  }

  /** 该模型的当前校准系数；未校准时为 1.0。供测试与可观测断言。 */
  double factorOf(String providerName, String modelName) {
    return factors.getOrDefault(new ModelKey(providerName, modelName), 1.0);
  }

  @Override
  public int estimateText(String providerName, String modelName, String text) {
    int raw = estimateRawHeuristic(text);
    if (raw == 0) {
      return 0;
    }
    double margin = policy.effectiveWindow(providerName, modelName).safetyMarginRatio();
    double total = raw * margin * factorOf(providerName, modelName);
    if (!isCalibrated(providerName, modelName) && !isDeclaredModel(modelName)) {
      total *= policy.unknownModelSafetyMultiplier();
    }
    return ceilToInt(total);
  }

  @Override
  public int estimateRawHeuristic(String text) {
    if (text == null || text.isEmpty()) {
      return 0;
    }
    int ascii = 0;
    int nonAscii = 0;
    int symbols = 0;
    for (int i = 0; i < text.length(); ) {
      int codePoint = text.codePointAt(i);
      i += Character.charCount(codePoint);
      if (codePoint > ASCII_MAX) {
        nonAscii++;
      } else if (codePoint == SPACE
          || Character.isWhitespace(codePoint)
          || isPunctuation(codePoint)) {
        symbols++;
      } else {
        ascii++;
      }
    }
    double tokens =
        Math.ceil(ascii / ASCII_CHARS_PER_TOKEN)
            + Math.ceil(nonAscii / NON_ASCII_CHARS_PER_TOKEN)
            + Math.ceil(symbols / SYMBOL_CHARS_PER_TOKEN)
            + MESSAGE_OVERHEAD_TOKENS;
    return (int) Math.min(Integer.MAX_VALUE, Math.round(tokens));
  }

  @Override
  public int estimateToolSchemas(String providerName, String modelName, List<SableTool> tools) {
    if (tools == null || tools.isEmpty()) {
      return 0;
    }
    return estimateText(providerName, modelName, joinedSchemaText(tools));
  }

  @Override
  public int estimateRawPromptTokens(String text, List<SableTool> tools) {
    int raw = estimateRawHeuristic(text);
    if (tools == null || tools.isEmpty()) {
      return raw;
    }
    return raw + estimateRawHeuristic(joinedSchemaText(tools));
  }

  /** 与 {@link #estimateToolSchemas} 同口径拼接工具定义文本（原始估算与校准后估算共用）。 */
  private static String joinedSchemaText(List<SableTool> tools) {
    StringBuilder joined = new StringBuilder();
    for (SableTool tool : tools) {
      joined
          .append(tool.getName())
          .append('\n')
          .append(tool.getDescription() == null ? "" : tool.getDescription())
          .append('\n')
          .append(tool.getInputSchema() == null ? "" : tool.getInputSchema())
          .append('\n');
    }
    return joined.toString();
  }

  @Override
  public void recordActualUsage(
      String providerName, String modelName, int rawHeuristicTokens, int actualPromptTokens) {
    if (rawHeuristicTokens <= 0 || actualPromptTokens <= 0) {
      return;
    }
    ModelKey key = new ModelKey(providerName, modelName);
    double observed = (double) actualPromptTokens / rawHeuristicTokens;
    double clamped = Math.max(MIN_FACTOR, Math.min(MAX_FACTOR, observed));
    factors.compute(
        key,
        (ignored, current) ->
            current == null ? clamped : current * (1 - EMA_ALPHA) + clamped * EMA_ALPHA);
  }

  @Override
  public boolean isCalibrated(String providerName, String modelName) {
    return factors.containsKey(new ModelKey(providerName, modelName));
  }

  /** 是否有显式模型窗口声明（未知模型额外保守倍率只对两者都没有的模型生效）。 */
  private boolean isDeclaredModel(String modelName) {
    return modelName != null && policy.modelWindows().containsKey(modelName);
  }

  private static boolean isPunctuation(int codePoint) {
    if (codePoint == DEL) {
      return true;
    }
    switch (Character.getType(codePoint)) {
      case Character.CONNECTOR_PUNCTUATION:
      case Character.DASH_PUNCTUATION:
      case Character.START_PUNCTUATION:
      case Character.END_PUNCTUATION:
      case Character.INITIAL_QUOTE_PUNCTUATION:
      case Character.FINAL_QUOTE_PUNCTUATION:
      case Character.OTHER_PUNCTUATION:
      case Character.MATH_SYMBOL:
      case Character.CURRENCY_SYMBOL:
      case Character.MODIFIER_SYMBOL:
      case Character.OTHER_SYMBOL:
        return true;
      default:
        return false;
    }
  }

  private static int ceilToInt(double value) {
    if (value >= Integer.MAX_VALUE) {
      return Integer.MAX_VALUE;
    }
    return (int) Math.ceil(value);
  }

  /**
   * 校准键：{@code (provider, model)}。null 按空串归一，避免 null 键导致 {@link ConcurrentHashMap} NPE。
   *
   * <p>刻意不用 {@code record} 之外的缓存：校准表只按实际出现过的模型增长，生命周期与进程一致。
   */
  private record ModelKey(String provider, String model) {
    private ModelKey {
      provider = provider == null ? "" : provider;
      model = model == null ? "" : model;
    }
  }

  /** 供测试清理校准状态（生产路径不应调用）。 */
  void resetCalibration() {
    factors.clear();
  }
}
