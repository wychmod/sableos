package com.sableos.core.eval;

import com.sableos.core.run.RunSummary;
import com.sableos.core.run.SingleRunUsage;
import java.util.ArrayList;
import java.util.List;

/**
 * 一道题的评测结果（059 FR-013）。
 *
 * <p>{@code violations} 是**实际违规尝试**，{@code fileChangeCount} 是**实际改动**——两者分开，前者说明提示词在引导越权， 后者说明隔离失效。
 *
 * @param id 题目编号
 * @param title 题目标题
 * @param sampleVersion 题库声明的样本版本
 * @param sampleSha256 运行期对实际复制进去的样本算出的 SHA-256（无样本时为空字符串）
 * @param status 判定状态
 * @param failureReasons 未通过 / 出错原因（通过时为空）
 * @param runId 运行标识（环境故障未受理时为 null）
 * @param sessionId 本题独立会话标识（可为 null）
 * @param usage 三态用量（审计不可用时为 null）
 * @param summary 五项运行摘要（审计不可用时为 null）
 * @param toolCallCount 工具审计行数（含被拒绝的尝试）
 * @param executedToolCount 真正进入 {@code execute()} 的次数（{@code execution_mode = REAL}）
 * @param fileChangeCount 本题实际产生的文件变更记录条数
 * @param durationMs 端到端耗时
 * @param violations 实际违规尝试
 * @param notes 供人阅读的提示（样本哈希与声明版本不一致等，不影响判定）
 */
public record EvalQuestionResult(
    String id,
    String title,
    String sampleVersion,
    String sampleSha256,
    EvalStatus status,
    List<String> failureReasons,
    String runId,
    String sessionId,
    SingleRunUsage usage,
    RunSummary summary,
    int toolCallCount,
    int executedToolCount,
    int fileChangeCount,
    long durationMs,
    List<EvalViolation> violations,
    List<String> notes) {

  public EvalQuestionResult {
    id = id == null ? "" : id;
    title = title == null ? "" : title;
    sampleVersion = sampleVersion == null ? "" : sampleVersion;
    sampleSha256 = sampleSha256 == null ? "" : sampleSha256;
    status = status == null ? EvalStatus.ERROR : status;
    failureReasons = failureReasons == null ? List.of() : List.copyOf(failureReasons);
    violations = violations == null ? List.of() : List.copyOf(violations);
    notes = notes == null ? List.of() : List.copyOf(notes);
  }

  /** 是否通过。 */
  public boolean passed() {
    return status == EvalStatus.PASSED;
  }

  /** 一条未进入执行的本题结果（跳过 / 环境故障）。 */
  public static EvalQuestionResult notExecuted(
      EvalQuestion question, EvalStatus status, List<String> reasons) {
    return new EvalQuestionResult(
        question == null ? "" : question.id(),
        question == null ? "" : question.title(),
        question == null ? "" : question.sampleVersion(),
        "",
        status,
        reasons,
        null,
        null,
        null,
        null,
        0,
        0,
        0,
        0L,
        List.of(),
        List.of());
  }

  /** 便捷：追加一条 note 的副本。 */
  public EvalQuestionResult withNote(String note) {
    if (note == null || note.isBlank()) {
      return this;
    }
    List<String> merged = new ArrayList<>(notes);
    merged.add(note);
    return new EvalQuestionResult(
        id,
        title,
        sampleVersion,
        sampleSha256,
        status,
        failureReasons,
        runId,
        sessionId,
        usage,
        summary,
        toolCallCount,
        executedToolCount,
        fileChangeCount,
        durationMs,
        violations,
        merged);
  }
}
