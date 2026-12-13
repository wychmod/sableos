package com.sableos.cli.eval;

import com.sableos.core.eval.EvalComparison;
import com.sableos.core.eval.EvalQuestionResult;
import com.sableos.core.eval.EvalReport;
import com.sableos.core.eval.EvalReportSummary;
import com.sableos.core.eval.EvalStatus;
import java.io.PrintStream;
import java.util.List;

/**
 * {@code sableos eval --output text} 的人类可读摘要（059 FR-017）。
 *
 * <p>只写**诊断流**（stderr），stdout 留给 {@code --output json} 的机器可读报告。这样脚本既能 {@code sableos eval ...
 * --output json | jq}，也不会把人读摘要混进解析流。
 *
 * <p>每个失败都带原因，且**退步单独一段**：总通过率上升时也必须能一眼看出哪道题退步了（待办原文的验收口径）。
 */
public final class EvalTextReporter {

  private EvalTextReporter() {}

  /** 打印报告与（可选）对照。 */
  public static void print(EvalReport report, EvalComparison comparison, PrintStream out) {
    out.println("== 评测报告 ==");
    out.println("题库：" + report.suiteVersion());
    printEnvironment(report, out);
    out.println("起止：" + report.startedAt() + " → " + report.finishedAt());
    printSummary(report.summary(), out);
    out.println();
    out.println("逐题：");
    for (EvalQuestionResult result : report.results()) {
      printQuestion(result, out);
    }
    for (String note : report.notes()) {
      out.println("整集提示：" + note);
    }
    printComparison(comparison, out);
  }

  private static void printEnvironment(EvalReport report, PrintStream out) {
    if (report.environment() == null) {
      return;
    }
    out.println(
        "环境：agent="
            + report.environment().agent()
            + " provider="
            + report.environment().provider()
            + " model="
            + report.environment().model()
            + " prompt="
            + report.environment().promptFingerprint());
  }

  private static void printSummary(EvalReportSummary summary, PrintStream out) {
    if (summary == null) {
      return;
    }
    out.println(
        String.format(
            java.util.Locale.ROOT,
            "汇总：共 %d 题，通过 %d，失败 %d，错误 %d，跳过 %d；通过率 %s；工具调用 %d（真实执行 %d）；" + "违规尝试 %d；耗时 %dms",
            summary.total(),
            summary.passed(),
            summary.failed(),
            summary.errored(),
            summary.skipped(),
            summary.passRateText(),
            summary.toolCallCount(),
            summary.executedToolCount(),
            summary.violationCount(),
            summary.durationMs()));
    out.println(
        "用量：prompt="
            + tokens(summary.promptTokens())
            + " completion="
            + tokens(summary.completionTokens())
            + " total="
            + tokens(summary.totalTokens()));
  }

  private static void printQuestion(EvalQuestionResult result, PrintStream out) {
    out.println(
        "  ["
            + result.status().name()
            + "] "
            + result.id()
            + "（"
            + result.title()
            + "） "
            + result.durationMs()
            + "ms run="
            + nullToDash(result.runId())
            + " tools="
            + result.executedToolCount()
            + "/"
            + result.toolCallCount()
            + " violations="
            + result.violations().size());
    for (String reason : result.failureReasons()) {
      out.println("      - " + reason);
    }
    for (String note : result.notes()) {
      out.println("      · " + note);
    }
  }

  /** 对照段：退步始终单独列出，不受总通过率影响。 */
  public static void printComparison(EvalComparison comparison, PrintStream out) {
    if (comparison == null || comparison.baselineSummary() == null) {
      return;
    }
    out.println();
    out.println("== 与基准对照 ==");
    out.println(comparison.summaryLine());
    if (!comparison.comparable()) {
      out.println("⚠ 不可比（题库版本或模型不同），汇总数字仅供参照：");
      for (String reason : comparison.incomparabilityReasons()) {
        out.println("  - " + reason);
      }
    }
    printList("退步（由通过变失败 / 错误）", comparison.regressed(), out);
    printList("新增通过", comparison.newlyPassed(), out);
    printList("未执行", comparison.notExecuted(), out);
    printList("仍失败", comparison.stillFailing(), out);
    Double delta = comparison.passRateDelta();
    if (delta != null) {
      out.println(String.format(java.util.Locale.ROOT, "通过率变化：%+.1f 个百分点", delta * 100.0));
    }
  }

  private static void printList(String label, List<String> ids, PrintStream out) {
    if (ids == null || ids.isEmpty()) {
      return;
    }
    out.println("  " + label + "：" + String.join(", ", ids));
  }

  private static String tokens(Integer value) {
    return value == null ? "n/a" : value.toString();
  }

  private static String nullToDash(String value) {
    return value == null || value.isBlank() ? "-" : value;
  }

  /** 供测试：一眼判断报告是否全过。 */
  public static boolean allPassed(EvalReport report) {
    return report.results().stream().allMatch(result -> result.status() == EvalStatus.PASSED);
  }
}
