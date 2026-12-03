package com.sableos.core.prompt;

import java.io.Serial;
import java.io.Serializable;
import java.util.List;

/**
 * 单次上下文组装的预算分配快照（契约 §2.1）：可观测、可断言，用于 TC-019-01 / TC-019-02。
 *
 * <p>{@code totalEstimatedInputTokens + reservedOutputTokens} 在正常发送前恒满足 {@code <=
 * modelWindowTokens}； 必需段超限时 {@link PromptBuilder} 会抛 {@link BudgetExceededException}，而不会带着越限请求调用
 * Provider。
 *
 * @param providerName provider 名
 * @param modelName 模型名
 * @param knownModel 是否为已声明窗口或已校准的模型
 * @param calibrated 是否收到过真实用量校准
 * @param modelWindowTokens 模型窗口 W
 * @param reservedOutputTokens 预留输出 R（已按比例上限钳过）
 * @param availableInputTokens 可用输入上限 {@code W - R}
 * @param systemPromptTokens 系统 / Agent 指令段
 * @param coreMemoryTokens 核心长期记忆段（永不截断）
 * @param toolSchemasTokens 工具定义段
 * @param currentTaskTokens 当前任务边界提示语 + 最后一条 USER 消息
 * @param framingTokens 段落分隔、角色前缀等固定结构开销
 * @param summaryTokens 采用的会话摘要段
 * @param historyTokens 近期历史段
 * @param totalEstimatedInputTokens 输入合计
 * @param trimmedUnitCount 被整组裁掉的历史单元数
 * @param referencedToolResultCount 被替换为引用的工具结果条数
 * @param exceeded 是否必需段已超限
 * @param overflowTokens 超限 token 数（未超限为 0）
 * @param adjustableSources 按 token 占比降序的可调整来源
 */
public record BudgetBreakdown(
    String providerName,
    String modelName,
    boolean knownModel,
    boolean calibrated,
    int modelWindowTokens,
    int reservedOutputTokens,
    int availableInputTokens,
    int systemPromptTokens,
    int coreMemoryTokens,
    int toolSchemasTokens,
    int currentTaskTokens,
    int framingTokens,
    int summaryTokens,
    int historyTokens,
    int totalEstimatedInputTokens,
    int trimmedUnitCount,
    int referencedToolResultCount,
    boolean exceeded,
    int overflowTokens,
    List<String> adjustableSources)
    implements Serializable {

  @Serial private static final long serialVersionUID = 1L;

  public BudgetBreakdown {
    adjustableSources = adjustableSources == null ? List.of() : List.copyOf(adjustableSources);
  }

  /** 必需输入合计（永不截断）：system + coreMemory + toolSchemas + currentTask + framing。 */
  public int mandatoryInputTokens() {
    return systemPromptTokens
        + coreMemoryTokens
        + toolSchemasTokens
        + currentTaskTokens
        + framingTokens;
  }

  /** 可编排段合计：summary + history。 */
  public int flexibleInputTokens() {
    return summaryTokens + historyTokens;
  }

  /** 估算总占用（输入 + 预留输出）；正常发送前恒满足 {@code <= modelWindowTokens}。 */
  public int totalWithReservedOutput() {
    return totalEstimatedInputTokens + reservedOutputTokens;
  }

  /**
   * 人类可读的超限说明（进入 {@link BudgetExceededException#getMessage()} 与 018 运行终态）。
   *
   * <p>按真实构成输出：必需段超限时说明「必需输入 + 预留输出」；渲染后越限时说明「总输入 + 预留输出」。 超出量恒取「实际总占用 −
   * 模型窗口」，不会出现两段数字对不上的自相矛盾提示（Minor 6）。
   *
   * <p>只回显系统自算的 token 数字与固定来源名，不拼接任何用户可控文本，可安全进入响应体与日志。
   */
  public String describeOverflow() {
    int total = totalEstimatedInputTokens + reservedOutputTokens;
    boolean mandatoryOverflow = totalEstimatedInputTokens <= mandatoryInputTokens();
    StringBuilder message = new StringBuilder();
    message.append("上下文预算不足：");
    if (mandatoryOverflow) {
      message
          .append("必需输入(")
          .append(mandatoryInputTokens())
          .append(") + 预留输出(")
          .append(reservedOutputTokens)
          .append(") = ")
          .append(mandatoryInputTokens() + reservedOutputTokens);
    } else {
      message
          .append("总输入(必需 ")
          .append(mandatoryInputTokens())
          .append(" + 摘要 ")
          .append(summaryTokens)
          .append(" + 历史 ")
          .append(historyTokens)
          .append(") = ")
          .append(totalEstimatedInputTokens)
          .append(" + 预留输出(")
          .append(reservedOutputTokens)
          .append(") = ")
          .append(total);
    }
    message
        .append(" 超过模型窗口(")
        .append(modelWindowTokens)
        .append(")，超出 ")
        .append(Math.max(0, total - modelWindowTokens))
        .append(" tokens");
    if (!adjustableSources.isEmpty()) {
      message.append("；可调整来源：");
      for (int i = 0; i < adjustableSources.size(); i++) {
        if (i > 0) {
          message.append(", ");
        }
        String source = adjustableSources.get(i);
        message.append(source).append('(').append(sourceTokens(source)).append(')');
      }
    }
    return message.toString();
  }

  private int sourceTokens(String source) {
    return switch (source) {
      case "systemPrompt" -> systemPromptTokens;
      case "coreMemory" -> coreMemoryTokens;
      case "toolSchemas" -> toolSchemasTokens;
      case "currentTask" -> currentTaskTokens;
      case "reservedOutput" -> reservedOutputTokens;
      default -> 0;
    };
  }
}
