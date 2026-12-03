package com.sableos.core.prompt;

import com.sableos.core.tool.SableTool;
import java.util.List;

/**
 * Token 估算与真实用量校准契约（契约 §1.2）。实现必须线程安全，且不得在阻塞 I/O 外层持有 {@code synchronized}（AGENTS.md §5.2）。
 *
 * <p>所有估算都是「宁高勿低」的保守上界：估算略高只会让上下文更早收缩，估算偏低才会把请求送进上游的 {@code context_length_exceeded}。
 */
public interface TokenEstimator {

  /**
   * 估算一段文本在目标模型下的 token 数（已包含安全倍率与在线校准系数）。
   *
   * @param providerName provider 名（校准键的一部分）
   * @param modelName 模型名（校准键的一部分）
   * @param text 文本；null 按空串处理
   * @return 非负估算值
   */
  int estimateText(String providerName, String modelName, String text);

  /** 返回未乘在线校准系数与安全倍率的原始启发式估算值，供收到真实 Usage 时计算观察比率。 */
  int estimateRawHeuristic(String text);

  /**
   * 估算一次真实请求的原始启发式输入 token（正文 + 本次注入的工具定义）。
   *
   * <p>校准的分子是上游真实 {@code promptTokens}，它包含工具 schema；分母必须同口径，否则工具越多观察比率越高，校准系数被系统性抬高，
   * 造成过度裁剪甚至误报超限。默认实现只算正文，供非启发式实现保守复用。
   *
   * @param text 最终提示词正文
   * @param tools 本次注入的工具定义；null / 空表按无工具处理
   * @return 非负的原始启发式估算值
   */
  default int estimateRawPromptTokens(String text, List<SableTool> tools) {
    return estimateRawHeuristic(text);
  }

  /** 估算本次可用工具定义（名称、描述、JSON schema）的 token 占用（已含安全倍率与校准）。 */
  int estimateToolSchemas(String providerName, String modelName, List<SableTool> tools);

  /**
   * 用真实 Provider 返回的 {@code promptTokens} 校准该模型的估算倍率（EMA 平滑并做上下界钳位）。
   *
   * <p>{@code actualPromptTokens <= 0} 或 {@code rawHeuristicTokens <= 0} 时忽略，保持既有保守系数不变。
   */
  void recordActualUsage(
      String providerName, String modelName, int rawHeuristicTokens, int actualPromptTokens);

  /** 是否已针对该模型收到至少一次真实用量校准。 */
  boolean isCalibrated(String providerName, String modelName);
}
