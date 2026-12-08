package com.sableos.core.react;

import com.sableos.core.interaction.CompositeTargetVersionResolver;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.tool.ToolResult;
import java.util.Locale;

/**
 * 一次运行内的「连续重复失败」计数（035 US3，FR-009 ~ FR-012）。
 *
 * <p><b>为什么是「运行内」状态而不是单例</b>：{@code ReActLoop} 是容器内共享的单例，计数若挂在循环实例上，两个并发运行会互相 覆盖计数——这正是 FR-012
 * 要禁止的。因此本类由 {@code ReActLoop} 在每次 {@code runWithReason} / {@code runIterations}
 * 开始时新建，只在本次运行的线程内使用，不跨线程共享。
 *
 * <h2>判据（FR-009 / FR-011）</h2>
 *
 * <p>只有同时满足以下三条才继续累加：<b>同一工具名</b>、<b>等价参数</b>、<b>同一种失败类别</b>；达到阈值即返回停止决定。任一
 * 项变化，或出现一次成功，计数立刻从零重新开始。只有只读工具参与计数（{@link
 * com.sableos.core.tool.ToolExecutionAttributes#readOnly()}）：写工具的失败不能作为提前收尾的理由，那会让「写入失败后重试」
 * 被误判成死循环。
 *
 * <h2>「等价参数」</h2>
 *
 * <p>复用 022 审批绑定的 {@code paramsHash} 口径（{@link
 * CompositeTargetVersionResolver#paramsHash}）——对按键递归排序后的 规范 JSON 取
 * SHA-256。两处必须是同一算法，否则同一个调用在审批与重复失败两处会得到不同指纹。
 *
 * <h2>「同一种失败类别」为什么不是完整错误文本相等</h2>
 *
 * <p>工具错误里常带行号、偏移量、耗时等每次都会变的量，直接相等会让「同一个错误」判不出来。这里先脱敏（{@link
 * SensitiveDataSanitizer}，含已配置密钥与常见凭据模式），再把空白折叠、把数字串归一并截断，得到一个稳定类别串。规范化刻意
 * 保守——只吸收「同一错误的不同措辞」，不做语义聚类，避免把不同失败合并；阈值与类别口径都可通过 {@code AGENT.md} 调整， 后续评估按工具调用记录（如 {@code A → B →
 * A → B → A} 模式）决定是否启用。
 */
public final class RepeatedFailureState {

  /** 失败类别的最大长度：足够区分不同错误，又不会把随机尾部带进判据。 */
  static final int CATEGORY_LIMIT = 120;

  /** 终态里失败摘要的最大长度（{@code runs.error_message} 是 TEXT，但摘要应保持可读）。 */
  static final int SUMMARY_LIMIT = 160;

  private final SensitiveDataSanitizer sanitizer;

  private String toolName;
  private String paramsHash;
  private String category;
  private int consecutive;
  private String lastToolCallId;
  private String lastSummary;

  /**
   * @param sanitizer 失败摘要脱敏器；null 时退回「只做模式脱敏、无已配置密钥」的实例
   */
  public RepeatedFailureState(SensitiveDataSanitizer sanitizer) {
    this.sanitizer =
        (sanitizer == null) ? new SensitiveDataSanitizer(java.util.List.of()) : sanitizer;
  }

  /** 达到阈值时的停止决定（FR-010）：触发停止的具体工具调用与其脱敏失败摘要。 */
  public record StopDecision(
      String toolCallId, String toolName, int consecutiveCount, String failureSummary) {

    /**
     * 写进 {@code runs.error_message} 的可读终态明细：工具调用 ID + 连续次数 + 脱敏失败摘要。
     *
     * @return 单行文本（不含换行，避免破坏日志与表格展示）
     */
    public String detail() {
      return "toolCallId="
          + (toolCallId == null ? "" : toolCallId)
          + " tool="
          + (toolName == null ? "" : toolName)
          + " consecutive="
          + consecutiveCount
          + " failure="
          + (failureSummary == null ? "" : failureSummary);
    }
  }

  /**
   * 观察一次工具调用结果，必要时推进或清零计数。
   *
   * @param call 本次工具调用（取工具名、参数原文与调用 ID）
   * @param result 工具执行结果（null 视为中性，不改变计数）
   * @param readOnly 该工具是否只读；非只读调用一律视为「工具变化」并清零，且永不计数
   * @param threshold 连续重复失败阈值（≥ 1；调用方已按 {@code Profile.RepeatedFailureConfig} 校验）
   * @return 达到阈值时返回停止决定；否则 null
   */
  public StopDecision observe(
      ToolCallRequest call, ToolResult result, boolean readOnly, int threshold) {
    if (call == null || result == null) {
      return null;
    }
    if (!readOnly) {
      // 写 / 外发 / 未知类别：既不能作为停止依据，也打断「连续」语义（FR-011「工具变化 → 清零」）。
      reset();
      return null;
    }
    if (result.success()) {
      // FR-011：中途一次成功即清零，之前累计的同工具失败不再算数。
      reset();
      return null;
    }
    String currentTool = call.name();
    String currentHash =
        CompositeTargetVersionResolver.paramsHash(currentTool, call.argumentsJson());
    String currentCategory = categoryOf(result);
    if (currentTool.equals(toolName)
        && currentHash.equals(paramsHash)
        && currentCategory.equals(category)) {
      consecutive++;
    } else {
      toolName = currentTool;
      paramsHash = currentHash;
      category = currentCategory;
      consecutive = 1;
    }
    lastToolCallId = call.id();
    lastSummary = summaryOf(result);
    if (consecutive >= threshold) {
      return new StopDecision(lastToolCallId, toolName, consecutive, lastSummary);
    }
    return null;
  }

  /** 当前连续次数（测试与诊断用）。 */
  public int consecutiveCount() {
    return consecutive;
  }

  private void reset() {
    toolName = null;
    paramsHash = null;
    category = null;
    consecutive = 0;
    lastToolCallId = null;
    lastSummary = null;
  }

  /**
   * 失败类别：脱敏 → 折叠空白 → 数字归一（行号 / 偏移 / 计数会变）→ 截断。
   *
   * <p>数字归一用字面量正则，且只替换「连续数字」，保留 {@code ERR_42} 这类结构差异之外的稳定部分。
   */
  String categoryOf(ToolResult result) {
    String collapsed = collapse(sanitizer.sanitize(rawError(result)).text());
    String normalized = collapsed.replaceAll("[0-9]+", "#");
    return SensitiveDataSanitizer.truncate(normalized, CATEGORY_LIMIT).toLowerCase(Locale.ROOT);
  }

  /** 终态摘要：脱敏 → 折叠空白 → 截断（保留原文大小写，便于人读）。 */
  String summaryOf(ToolResult result) {
    return SensitiveDataSanitizer.truncate(
        collapse(sanitizer.sanitize(rawError(result)).text()), SUMMARY_LIMIT);
  }

  private static String rawError(ToolResult result) {
    return result.errorMessage() == null ? "" : result.errorMessage();
  }

  private static String collapse(String value) {
    if (value == null || value.isEmpty()) {
      return "";
    }
    return value.replaceAll("\\s+", " ").trim();
  }
}
