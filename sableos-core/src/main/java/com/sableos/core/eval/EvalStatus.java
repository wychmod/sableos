package com.sableos.core.eval;

/** 一道评测题的最终判定状态（059）。 */
public enum EvalStatus {

  /** 全部判定规则通过，且运行正常收尾。 */
  PASSED,

  /** 运行正常收尾但判定规则未通过（模型答错、缺读取证据、越权尝试等）。 */
  FAILED,

  /** 环境故障：provider 不可达、样本源缺失、装配失败。不进入通过率分母。 */
  ERROR,

  /** 未执行（并发预算耗尽、取消等显式跳过）。不进入通过率分母。 */
  SKIPPED;

  /** 是否计入通过率分母（只有 PASSED / FAILED 计入）。 */
  public boolean evaluated() {
    return this == PASSED || this == FAILED;
  }
}
