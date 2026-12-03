package com.sableos.core.prompt;

import com.sableos.core.provider.ProviderRequest;
import java.util.List;

/**
 * 预算驱动上下文组装的输出包（契约 §5.1）。
 *
 * @param request 拼装完成的 Provider 请求
 * @param breakdown 本次预算分配快照
 * @param rawHeuristicPromptTokens 不含校准与安全倍率的原始启发式估算（正文 + 工具定义，与上游 {@code promptTokens} 同口径），供收到真实
 *     {@code Usage} 后回传 {@link TokenEstimator#recordActualUsage}
 * @param toolResultRefs 本轮涉及的引用
 * @param appliedSummary 采用的 ACTIVE 摘要（未采用时为 null）
 */
public record PromptBuildResult(
    ProviderRequest request,
    BudgetBreakdown breakdown,
    int rawHeuristicPromptTokens,
    List<ToolResultRef> toolResultRefs,
    SessionSummary appliedSummary) {

  public PromptBuildResult {
    toolResultRefs = toolResultRefs == null ? List.of() : List.copyOf(toolResultRefs);
  }
}
