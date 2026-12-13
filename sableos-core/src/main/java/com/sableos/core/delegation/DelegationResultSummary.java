package com.sableos.core.delegation;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 调查类工单摘要的结构化收口（052）：保证回传父会话的摘要包含「结论 / 依据 / 未验证项」三段。
 *
 * <p>输入必须是<b>已脱敏</b>文本（先 {@code SensitiveDataSanitizer}，再判结构）——否则脱敏可能吃掉标题， 导致「明明有依据却报缺失」。输出总长受
 * {@code summaryMaxChars} 约束：
 *
 * <ol>
 *   <li>三段齐全且未超限：原样保留三段正文；
 *   <li>超限但折叠依据后仍放得下：保留「结论 + 未验证项」，依据折叠为「依据见子会话 {@code childSessionId}」；
 *   <li>折叠后仍超限：结论与未验证项按剩余预算分摊截断，依据始终只留折叠提示。
 * </ol>
 *
 * <p>任何一段缺失（或标题存在但正文为空）都写入明确的缺失标注，而不是静默省略。
 */
public final class DelegationResultSummary {

  /** 缺失标注：结论段。 */
  public static final String MISSING_CONCLUSION = "未提供『结论』段";

  /** 缺失标注：依据段。 */
  public static final String MISSING_EVIDENCE = "未提供『依据』段";

  /** 缺失标注：未验证项段。 */
  public static final String MISSING_UNVERIFIED = "未提供『未验证项』段";

  /** 依据折叠提示前缀；后接子会话标识。 */
  public static final String EVIDENCE_FOLD_PREFIX = "依据见子会话 `";

  private static final String EVIDENCE_FOLD_SUFFIX = "`（摘要超限，依据未随摘要回传）";

  private static final String LINE_SEPARATOR = "\n";
  private static final String ELLIPSIS = "…";
  private static final char HEADING_MARK = '#';
  private static final int MIN_HEADING_LEVEL = 2;

  private static final String CONCLUSION = "结论";
  private static final String EVIDENCE = "依据";
  private static final String UNVERIFIED = "未验证项";

  private DelegationResultSummary() {}

  /**
   * 渲染三段式摘要。
   *
   * @param sanitizedText 已脱敏的答复正文
   * @param childSessionId 子会话标识（依据折叠时的回查锚点）
   * @param maxChars 摘要总长上限（字符）
   * @return 结构完整、长度受控的摘要；空正文返回空串
   */
  public static String render(String sanitizedText, String childSessionId, int maxChars) {
    if (sanitizedText == null || sanitizedText.isBlank()) {
      return "";
    }
    Sections sections = Sections.parse(sanitizedText);
    String full = format(sections.conclusion(), sections.evidence(), sections.unverified());
    if (full.length() <= maxChars) {
      return full;
    }
    String foldedEvidence = foldEvidence(childSessionId);
    String folded = format(sections.conclusion(), foldedEvidence, sections.unverified());
    if (folded.length() <= maxChars) {
      return folded;
    }
    return balancedFold(sections.conclusion(), foldedEvidence, sections.unverified(), maxChars);
  }

  /** 依据折叠提示（供测试与说明引用）。 */
  public static String foldEvidence(String childSessionId) {
    return EVIDENCE_FOLD_PREFIX
        + (childSessionId == null ? "" : childSessionId)
        + EVIDENCE_FOLD_SUFFIX;
  }

  private static String balancedFold(
      String conclusion, String foldedEvidence, String unverified, int maxChars) {
    int overhead = format("", "", "").length() + foldedEvidence.length();
    int budget = maxChars - overhead;
    if (budget <= 0) {
      // 上限小到连三段标题都装不下：只能按上限硬截断，保证「总长受约束」优先于结构。
      return truncate(format(conclusion, foldedEvidence, unverified), maxChars);
    }
    String keptConclusion = truncateWithMarker(conclusion, budget / 2);
    String keptUnverified = truncateWithMarker(unverified, budget - keptConclusion.length());
    String rendered = format(keptConclusion, foldedEvidence, keptUnverified);
    return rendered.length() <= maxChars ? rendered : truncate(rendered, maxChars);
  }

  private static String format(String conclusion, String evidence, String unverified) {
    return DelegationTaskTemplate.HEADING_CONCLUSION
        + "\n"
        + conclusion
        + "\n\n"
        + DelegationTaskTemplate.HEADING_EVIDENCE
        + "\n"
        + evidence
        + "\n\n"
        + DelegationTaskTemplate.HEADING_UNVERIFIED
        + "\n"
        + unverified;
  }

  private static String truncateWithMarker(String text, int limit) {
    if (limit <= 0) {
      return "";
    }
    if (text.length() <= limit) {
      return text;
    }
    if (limit == 1) {
      return ELLIPSIS;
    }
    return text.substring(0, limit - 1) + ELLIPSIS;
  }

  private static String truncate(String text, int limit) {
    return text.length() <= limit ? text : text.substring(0, limit);
  }

  /** 解析出的三段正文；标题缺失与标题下正文为空统一转成同一组「未提供」标注（对主 Agent 而言都是「没有依据」）。 */
  private record Sections(String conclusion, String evidence, String unverified) {

    static Sections parse(String text) {
      Map<String, StringBuilder> bodies = new LinkedHashMap<>();
      StringBuilder preamble = new StringBuilder();
      StringBuilder current = preamble;
      for (String line : text.split(LINE_SEPARATOR, -1)) {
        String key = headingKey(line);
        if (key == null) {
          current.append(line).append(LINE_SEPARATOR);
        } else {
          current = bodies.computeIfAbsent(key, ignored -> new StringBuilder());
        }
      }
      String conclusion = body(bodies, CONCLUSION);
      if (MISSING_CONCLUSION.equals(conclusion) && !preamble.toString().isBlank()) {
        conclusion = preamble.toString().trim();
      }
      return new Sections(conclusion, body(bodies, EVIDENCE), body(bodies, UNVERIFIED));
    }

    private static String body(Map<String, StringBuilder> bodies, String key) {
      StringBuilder builder = bodies.get(key);
      if (builder == null || builder.toString().isBlank()) {
        return switch (key) {
          case CONCLUSION -> MISSING_CONCLUSION;
          case EVIDENCE -> MISSING_EVIDENCE;
          default -> MISSING_UNVERIFIED;
        };
      }
      return builder.toString().trim();
    }

    /** 识别 {@code ## 标题} / {@code ### 标题}；其他行返回 null。 */
    private static String headingKey(String line) {
      if (line == null) {
        return null;
      }
      String trimmed = line.trim();
      int index = 0;
      while (index < trimmed.length() && trimmed.charAt(index) == HEADING_MARK) {
        index++;
      }
      if (index < MIN_HEADING_LEVEL
          || index >= trimmed.length()
          || !Character.isWhitespace(trimmed.charAt(index))) {
        return null;
      }
      String title = trimmed.substring(index).trim();
      if (CONCLUSION.equals(title) || EVIDENCE.equals(title) || UNVERIFIED.equals(title)) {
        return title;
      }
      return null;
    }
  }
}
