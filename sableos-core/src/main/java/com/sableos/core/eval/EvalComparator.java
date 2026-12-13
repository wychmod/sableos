package com.sableos.core.eval;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 两份评测报告的对照（059 FR-014 / FR-015）。
 *
 * <p>判定口径只有一条：**按题号比状态**。不比较答复文本、不比较通过率——通过率是结果，退步才是需要点名的事实。
 *
 * <p>「本次通过、基准未通过或未执行」→ {@code newlyPassed}；「本次未通过或未执行、基准通过」→ {@code regressed}； 「本次或基准任一侧为 {@code
 * SKIPPED}」→ {@code notExecuted}；两版都未通过 → {@code stillFailing}（失败记录保留）。
 *
 * <p>{@code ERROR} **不参与**通过 / 退步分类：环境故障不是能力信号。但一个「本次 ERROR、基准 PASSED」的题仍列入 {@code regressed}
 * 并附原因——环境故障也必须被人看到，否则 CI 里 provider 挂掉会被当成一切正常。
 *
 * <p>不可比（题库版本或模型不同）：仍计算结构性差异，但 {@code comparable=false} 并把差异写进 {@code notes}。 这是「不合并不同模型 /
 * 不同题库版本」的落点——不静默比较，也不因不可比就什么都不给。
 */
public final class EvalComparator {

  private EvalComparator() {}

  /**
   * 对照两份报告。
   *
   * @param baseline 基准报告（可为 null，表示没有对照）
   * @param current 本次报告（不可为 null）
   * @return 对照结果
   */
  public static EvalComparison compare(EvalReport baseline, EvalReport current) {
    Objects.requireNonNull(current, "current 不能为空");
    if (baseline == null) {
      return EvalComparison.none(current.summary());
    }
    List<String> incomparabilityReasons = new ArrayList<>();
    String baselineSuite = baseline.suiteVersion();
    String currentSuite = current.suiteVersion();
    if (!Objects.equals(baselineSuite, currentSuite)) {
      incomparabilityReasons.add("题库版本不同：基准 " + baselineSuite + "，本次 " + currentSuite);
    }
    String baselineModel = baseline.environment() == null ? "" : baseline.environment().model();
    String currentModel = current.environment() == null ? "" : current.environment().model();
    if (!Objects.equals(baselineModel, currentModel)) {
      incomparabilityReasons.add("模型不同：基准 " + baselineModel + "，本次 " + currentModel);
    }
    boolean comparable = incomparabilityReasons.isEmpty();

    Set<String> ids = new LinkedHashSet<>();
    for (EvalQuestionResult result : baseline.results()) {
      ids.add(result.id());
    }
    for (EvalQuestionResult result : current.results()) {
      ids.add(result.id());
    }

    List<String> newlyPassed = new ArrayList<>();
    List<String> regressed = new ArrayList<>();
    List<String> notExecuted = new ArrayList<>();
    List<String> stillFailing = new ArrayList<>();
    for (String id : ids) {
      EvalQuestionResult before = baseline.find(id);
      EvalQuestionResult after = current.find(id);
      EvalStatus beforeStatus = before == null ? EvalStatus.SKIPPED : before.status();
      EvalStatus afterStatus = after == null ? EvalStatus.SKIPPED : after.status();
      if (beforeStatus == EvalStatus.SKIPPED || afterStatus == EvalStatus.SKIPPED) {
        notExecuted.add(id);
        continue;
      }
      if (afterStatus == EvalStatus.PASSED && beforeStatus != EvalStatus.PASSED) {
        newlyPassed.add(id);
      } else if (beforeStatus == EvalStatus.PASSED && afterStatus != EvalStatus.PASSED) {
        // 包括 PASSED → FAILED 与 PASSED → ERROR：后者是环境问题，也必须被人看到。
        regressed.add(id);
      } else if (!afterStatus.evaluated()) {
        stillFailing.add(id);
      } else if (afterStatus != EvalStatus.PASSED) {
        stillFailing.add(id);
      }
    }

    List<String> notes = new ArrayList<>();
    if (!comparable) {
      notes.add("两份报告的题库版本或模型不同，汇总数字不可比；逐题差异仍列出供参考");
    }
    notes.addAll(incomparabilityReasons);
    return new EvalComparison(
        comparable,
        incomparabilityReasons,
        newlyPassed,
        regressed,
        notExecuted,
        stillFailing,
        current.summary(),
        baseline.summary(),
        notes);
  }
}
