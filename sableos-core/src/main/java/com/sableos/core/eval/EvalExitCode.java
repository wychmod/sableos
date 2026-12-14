package com.sableos.core.eval;

import java.util.List;

/**
 * {@code sableos eval} 的退出码（059 FR-018）。
 *
 * <p><b>自成一套，不复用 {@link com.sableos.core.run.SingleRunExitCode}</b>：033 的 {@code INPUT_ERROR = 2} 是
 * 「输入不合法」，脚本依赖它区分「我传错了」与「运行失败」。评测子命令里 {@code 2} 表示「有 ERROR（环境故障）」—— 同一退出码在两个命令里含义不同是约定好的例外，已写进 spec
 * 的 Clarifications。
 *
 * <p>优先级：存在 {@code FAILED} 返回 {@code 1}（判定失败比环境故障更需要人看），否则存在 {@code ERROR} 返回 {@code 2}， 否则 {@code
 * 0}。参数错误用 {@code 3}，绝不与 {@code 2} 混用。
 */
public enum EvalExitCode {
  /** 全部题目 {@code PASSED}（或题库为空但执行成功）。 */
  ALL_PASSED(0),
  /** 至少一道题判定失败。 */
  HAS_FAILED(1),
  /** 没有失败判定，但至少一道题环境故障。 */
  HAS_ERROR(2),
  /** 参数或题库错误（无法开始评测）。 */
  INPUT_ERROR(3);

  private final int code;

  EvalExitCode(int code) {
    this.code = code;
  }

  /** 进程退出码。 */
  public int code() {
    return code;
  }

  /**
   * 由逐题结果推导退出码。
   *
   * @param results 逐题结果；null 视为空
   * @return 优先级 {@code FAILED > ERROR > 0}
   */
  public static EvalExitCode from(List<EvalQuestionResult> results) {
    boolean failed = false;
    boolean errored = false;
    if (results != null) {
      for (EvalQuestionResult result : results) {
        if (result == null) {
          continue;
        }
        if (result.status() == EvalStatus.FAILED) {
          failed = true;
        } else if (result.status() == EvalStatus.ERROR) {
          errored = true;
        }
      }
    }
    if (failed) {
      return HAS_FAILED;
    }
    return errored ? HAS_ERROR : ALL_PASSED;
  }

  /** 由整份报告推导退出码。 */
  public static EvalExitCode from(EvalReport report) {
    return report == null ? ALL_PASSED : from(report.results());
  }
}
