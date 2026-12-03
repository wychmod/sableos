package com.sableos.core.prompt;

/**
 * 受控片段与内联引用占位符的格式化器（契约 §3）。
 *
 * <p>把超单结果预算的工具结果替换为确定性格式：引用头（ref_id / tool / original_chars / status）+ 首部节选 + 尾部节选 + 回查提示。原始
 * {@code SessionMessage} 与 {@code tool_invocations.result_json} 保持原样不改。
 *
 * <p>极小窗口时按剩余 token 预算动态缩短首尾字符数（最少保留一行紧凑引用头），并保证不产出半个 UTF-16 代理对。
 */
public final class ToolResultRefSnippetFormatter {

  private static final String CONDENSED = "[大工具结果已按上下文预算压缩]";
  private static final String HEAD_LABEL = "--- 片段（首部 %d 字）---";
  private static final String TAIL_LABEL = "--- 片段（尾部 %d 字）---";
  private static final String END_LABEL = "---";

  private ToolResultRefSnippetFormatter() {}

  /** 生成受控片段（默认策略）。 */
  public static String format(
      ToolResultRef ref, String originalContent, ContextBudgetPolicy policy) {
    return format(ref, originalContent, policy.snippetHeadChars(), policy.snippetTailChars());
  }

  /**
   * 生成受控片段。
   *
   * <p>片段永远不比原文更长：首尾节选按 {@code min(上限, 原文长度)} 取值，且当完整片段（含固定引用头）不短于原文时， 收缩首尾节选直到片段短于原文；仍不短于原文则退化为
   * {@link #compact(ToolResultRef)}，绝不出现「压缩后反而更长」。
   *
   * @param ref 引用元数据
   * @param originalContent 工具实际返回内容
   * @param headChars 首部保留字符数上限
   * @param tailChars 尾部保留字符数上限
   * @return 确定性受控片段文本；长度恒不超过原文（原文极短时原样返回）
   */
  public static String format(
      ToolResultRef ref, String originalContent, int headChars, int tailChars) {
    String content = originalContent == null ? "" : originalContent;
    int total = content.length();
    String compact = compact(ref);
    if (total <= compact.length()) {
      // 原文短到装不下引用头本身：任何片段都会更长，直接返回原文（调用方据此保留原文）。
      return content;
    }
    String best = "";
    int head = Math.max(0, Math.min(headChars, total));
    int tail = Math.max(0, Math.min(tailChars, total - head));
    while (true) {
      String candidate = render(ref, content, head, tail, total);
      if (candidate.length() < total) {
        best = candidate;
        break;
      }
      if (head == 0 && tail == 0) {
        return compact;
      }
      // 片段仍不短于原文：首尾各缩一半后重试（至少各减 1），保证单调收敛。
      head = Math.max(0, head - Math.max(1, head / 2));
      tail = Math.max(0, tail - Math.max(1, tail / 2));
    }
    return best;
  }

  private static String render(ToolResultRef ref, String content, int head, int tail, int total) {
    String headText = safeSubstring(content, 0, head);
    String tailText = tail == 0 ? "" : safeSubstring(content, total - tail, total);

    StringBuilder out =
        new StringBuilder(CONDENSED.length() + headText.length() + tailText.length() + 320);
    out.append(CONDENSED).append('\n');
    out.append("ref_id: ").append(ref.refId()).append('\n');
    out.append("tool: ").append(ref.toolName()).append('\n');
    out.append("original_chars: ").append(total).append('\n');
    out.append("status: ").append(ref.status().name()).append('\n');
    if (head > 0) {
      out.append(String.format(HEAD_LABEL, headText.length())).append('\n');
      out.append(headText).append('\n');
      if (total - head - tail > 0) {
        out.append("...（中间省略 ").append(total - head - tail).append(" 字符）...").append('\n');
      }
    }
    if (tail > 0) {
      out.append(String.format(TAIL_LABEL, tailText.length())).append('\n');
      out.append(tailText).append('\n');
    }
    out.append(END_LABEL).append('\n');
    out.append("如需查看其余段落，可调用 read_tool_result(refId=\"")
        .append(ref.refId())
        .append("\", offsetChars=")
        .append(head)
        .append(", maxChars=4000)；授权用户可通过 /api/v1/sessions/")
        .append(ref.sessionId())
        .append("/tool-refs/")
        .append(ref.refId())
        .append(" 核查完整原始记录。");
    return out.toString();
  }

  /**
   * 生成紧到只剩引用头的最小占位符（极小窗口降级用）：不含首尾节选，只保留可定位与可回查的元数据。
   *
   * @param ref 引用元数据
   * @return 一行紧凑引用头
   */
  public static String compact(ToolResultRef ref) {
    return "[大工具结果已按上下文预算压缩] ref_id: "
        + ref.refId()
        + " tool: "
        + ref.toolName()
        + " original_chars: "
        + ref.originalChars()
        + " status: "
        + ref.status().name();
  }

  /** 按 UTF-16 安全截取：起止端落在代理对中间时各收缩 1 个 char，避免产生乱码。 */
  private static String safeSubstring(String content, int start, int end) {
    int safeStart = start;
    if (safeStart > 0
        && safeStart < content.length()
        && Character.isLowSurrogate(content.charAt(safeStart))
        && Character.isHighSurrogate(content.charAt(safeStart - 1))) {
      safeStart += 1;
    }
    int safeEnd = end;
    if (safeEnd > safeStart
        && safeEnd < content.length()
        && Character.isHighSurrogate(content.charAt(safeEnd - 1))
        && Character.isLowSurrogate(content.charAt(safeEnd))) {
      safeEnd -= 1;
    }
    if (safeEnd <= safeStart) {
      return "";
    }
    return content.substring(safeStart, safeEnd);
  }
}
