package com.sableos.core.eval;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 一次评测的完整报告（059 FR-013）：可落盘为 JSON，并作为下一次 {@code --baseline} 的输入。
 *
 * @param schemaVersion 报告 schema 版本
 * @param suiteVersion 题库版本
 * @param startedAt 开始时刻
 * @param finishedAt 结束时刻
 * @param environment 环境指纹
 * @param results 逐题结果（按题库声明顺序）
 * @param summary 汇总
 * @param notes 整集级提示（如工作区未纳入沙箱白名单）
 */
public record EvalReport(
    int schemaVersion,
    String suiteVersion,
    Instant startedAt,
    Instant finishedAt,
    EvalEnvironment environment,
    List<EvalQuestionResult> results,
    EvalReportSummary summary,
    List<String> notes) {

  /** 报告 schema 版本（与题库 schemaVersion 独立演进）。 */
  public static final int REPORT_SCHEMA = 1;

  public EvalReport {
    suiteVersion = suiteVersion == null ? "" : suiteVersion;
    results = results == null ? List.of() : List.copyOf(results);
    notes = notes == null ? List.of() : List.copyOf(notes);
    summary = summary == null ? EvalReportSummary.aggregate(results) : summary;
  }

  /** 按 id 查一题的结果；未命中返回 null。 */
  public EvalQuestionResult find(String id) {
    if (id == null) {
      return null;
    }
    for (EvalQuestionResult result : results) {
      if (id.equals(result.id())) {
        return result;
      }
    }
    return null;
  }

  /** 构造带自动汇总的报告。 */
  public static EvalReport of(
      String suiteVersion,
      Instant startedAt,
      Instant finishedAt,
      EvalEnvironment environment,
      List<EvalQuestionResult> results,
      List<String> notes) {
    List<EvalQuestionResult> items = results == null ? List.of() : results;
    return new EvalReport(
        REPORT_SCHEMA,
        suiteVersion,
        startedAt,
        finishedAt,
        environment,
        items,
        EvalReportSummary.aggregate(items),
        notes);
  }

  /** 追加一条整集级提示的副本。 */
  public EvalReport withNote(String note) {
    if (note == null || note.isBlank()) {
      return this;
    }
    List<String> merged = new ArrayList<>(notes);
    merged.add(note);
    return new EvalReport(
        schemaVersion, suiteVersion, startedAt, finishedAt, environment, results, summary, merged);
  }
}
