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
 * @param diagnostics 本次组装的取舍诊断（047）；仅在 {@link ContextDiagnosticsContext} 作用域内收集，其余情况为 null
 */
public record PromptBuildResult(
    ProviderRequest request,
    BudgetBreakdown breakdown,
    int rawHeuristicPromptTokens,
    List<ToolResultRef> toolResultRefs,
    SessionSummary appliedSummary,
    ContextDiagnostics diagnostics) {

  public PromptBuildResult {
    toolResultRefs = toolResultRefs == null ? List.of() : List.copyOf(toolResultRefs);
  }

  /** 兼容 047 之前的 5 参调用：不携带取舍诊断。 */
  public PromptBuildResult(
      ProviderRequest request,
      BudgetBreakdown breakdown,
      int rawHeuristicPromptTokens,
      List<ToolResultRef> toolResultRefs,
      SessionSummary appliedSummary) {
    this(request, breakdown, rawHeuristicPromptTokens, toolResultRefs, appliedSummary, null);
  }
}
