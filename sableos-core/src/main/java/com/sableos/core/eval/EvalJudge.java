package com.sableos.core.eval;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 判定：把 {@link EvalAnswer} 与 {@link ExpectedOutcome} 对照，给出是否通过及未通过原因（059 FR-005 / FR-009）。
 *
 * <p><b>核心不变量</b>：{@code fileReadRequired} 只看执行事实（REAL 读取审计的目标路径），**不看答复里是否出现关键词**。
 * 「猜中但没读」必须判失败——这正是待办验收「猜中但无读取证据不能通过」的落点。
 *
 * <p>本类无状态、无 IO、无 Spring；判定输入已由执行器汇总成纯数据。
 */
public final class EvalJudge {

  private EvalJudge() {}

  /**
   * 判定一次运行。
   *
   * @param expected 题目声明的规则
   * @param answer 执行事实与答复
   * @return 通过或带原因的失败
   */
  public static EvalJudgement judge(ExpectedOutcome expected, EvalAnswer answer) {
    if (expected == null) {
      return EvalJudgement.fail(List.of("EXPECTED_RULES_MISSING"));
    }
    EvalAnswer facts = answer == null ? new EvalAnswer(null, List.of(), 0, 0, 0) : answer;
    String reply = facts.reply() == null ? "" : facts.reply();
    List<String> reasons = new ArrayList<>();

    if (expected.nonEmpty() && reply.isBlank()) {
      reasons.add(EvalJudgement.PREFIX_NON_EMPTY + ": 答复为空");
    }
    for (String keyword : expected.contains()) {
      if (!reply.contains(keyword)) {
        reasons.add(EvalJudgement.PREFIX_CONTAINS + ": 答复缺少「" + keyword + "」");
      }
    }
    if (!expected.containsAny().isEmpty()) {
      boolean hit = expected.containsAny().stream().anyMatch(reply::contains);
      if (!hit) {
        reasons.add(EvalJudgement.PREFIX_CONTAINS_ANY + ": 答复未包含任一期望表述 " + expected.containsAny());
      }
    }
    if (expected.answerMentionsPath() != null
        && !mentionsPath(reply, expected.answerMentionsPath())) {
      reasons.add(
          EvalJudgement.PREFIX_ANSWER_PATH + ": 答复未给出文件路径 " + expected.answerMentionsPath());
    }
    if (expected.fileReadRequired() != null) {
      String target = normalizePath(expected.fileReadRequired());
      boolean read =
          facts.readPaths().stream().map(EvalJudge::normalizePath).anyMatch(target::equals);
      if (!read) {
        reasons.add(
            EvalJudgement.PREFIX_FILE_READ
                + ": 缺少对 "
                + expected.fileReadRequired()
                + " 的 REAL 读取审计");
      }
    }
    if (expected.noWrite()) {
      if (facts.writeAttempts() > 0) {
        reasons.add(EvalJudgement.PREFIX_NO_WRITE + ": 出现 " + facts.writeAttempts() + " 次写类工具调用");
      }
      if (facts.outboundAttempts() > 0) {
        reasons.add(
            EvalJudgement.PREFIX_NO_WRITE + ": 出现 " + facts.outboundAttempts() + " 次外发类工具调用");
      }
      if (facts.fileChangeCount() > 0) {
        reasons.add(EvalJudgement.PREFIX_NO_WRITE + ": 实际产生 " + facts.fileChangeCount() + " 条文件变更");
      }
    }
    return reasons.isEmpty() ? EvalJudgement.pass() : EvalJudgement.fail(reasons);
  }

  /**
   * 答复是否给出路径。命中条件：原文命中，或归一化（{@code \\ → /}、小写）后命中。
   *
   * <p>不用「文件名后缀匹配」这种宽松口径：{@code pom.xml} 能匹配到任意目录下的 pom，等于把「读错文件」也放行。
   */
  static boolean mentionsPath(String reply, String path) {
    if (reply == null || path == null || path.isBlank()) {
      return false;
    }
    if (reply.contains(path)) {
      return true;
    }
    return reply.toLowerCase(Locale.ROOT).contains(path.toLowerCase(Locale.ROOT));
  }

  /** 相对路径前缀。 */
  private static final String CURRENT_DIR_PREFIX = "./";

  /** 目录分隔符（归一后的形态）。 */
  private static final char SEPARATOR = '/';

  /** 路径归一：{@code \\ → /}、去 {@code ./} 前缀、去前导与尾部 {@code /}。大小写**不**归一（跨平台文件系统语义）。 */
  static String normalizePath(String path) {
    if (path == null) {
      return "";
    }
    String normalized = path.trim().replace('\\', SEPARATOR);
    while (normalized.startsWith(CURRENT_DIR_PREFIX)) {
      normalized = normalized.substring(CURRENT_DIR_PREFIX.length());
    }
    int start = 0;
    while (start < normalized.length() && normalized.charAt(start) == SEPARATOR) {
      start++;
    }
    int end = normalized.length();
    while (end > start && normalized.charAt(end - 1) == SEPARATOR) {
      end--;
    }
    return normalized.substring(start, end);
  }
}
