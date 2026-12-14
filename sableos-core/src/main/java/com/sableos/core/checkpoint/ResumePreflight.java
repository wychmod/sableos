package com.sableos.core.checkpoint;

import com.sableos.core.checkpoint.verify.ResumeVerdict;

/**
 * 恢复前的现场校验端口（057 FR-007；058 用真实核对实现）。
 *
 * <p><b>057 只给默认实现</b>：只回答「能不能恢复」，现场判定留给 058。058 用同签名实现覆盖默认值，并额外带出逐项明细与 可复核的在外操作——因此 {@link
 * Decision} 增加一个可空的 {@link ResumeVerdict}，既有四参构造保持兼容。
 *
 * <p>实现必须是**只读且快速**的：它在恢复受理之前同步执行，任何 IO 失败都应当返回 {@link Decision#blocked} 而不是抛异常——
 * 恢复被拦下是安全结论，恢复因为异常崩掉则不可诊断。
 */
public interface ResumePreflight {

  /**
   * 校验一次恢复是否允许。
   *
   * @param context 恢复上下文（运行、会话、快照、待核对项）
   * @return 校验结论
   */
  Decision check(ResumeContext context);

  /**
   * 校验结论。
   *
   * @param passed 是否通过
   * @param reasonCode 未通过时的稳定原因码（通过时为 null）
   * @param detail 未通过时的人类可读说明（通过时为 null）
   * @param pendingVerificationCount 需要人工核对的在外操作数（通过时也如实给出，供界面展示）
   * @param verdict 058 的完整核对结论（含逐项明细、已核实调用与缺结果调用）；057 的默认实现为 null
   */
  record Decision(
      boolean passed,
      String reasonCode,
      String detail,
      int pendingVerificationCount,
      ResumeVerdict verdict) {

    /** 057 兼容构造：只有四段结论，没有逐项核对明细。 */
    public Decision(
        boolean passed, String reasonCode, String detail, int pendingVerificationCount) {
      this(passed, reasonCode, detail, pendingVerificationCount, null);
    }

    /** 通过：默认实现的返回值，也用于「尚无核对实现」的部署。 */
    public static Decision pass(int pendingVerificationCount) {
      return new Decision(true, null, null, pendingVerificationCount, null);
    }

    /** 通过，并带出 058 的完整核对结论。 */
    public static Decision pass(ResumeVerdict.Pass verdict) {
      return new Decision(true, null, null, verdict.pendingVerificationCount(), verdict);
    }

    /**
     * 拦截。
     *
     * @param reasonCode 稳定原因码（058 定义具体取值）
     * @param detail 可读说明
     * @param pendingVerificationCount 待核对项数
     * @return 未通过的结论
     */
    public static Decision blocked(String reasonCode, String detail, int pendingVerificationCount) {
      return new Decision(false, reasonCode, detail, pendingVerificationCount, null);
    }

    /** 拦截，并带出 058 的完整核对结论（明细里含影响范围与核对方法）。 */
    public static Decision blocked(ResumeVerdict.Blocked verdict) {
      return new Decision(
          false,
          verdict.reasonCode(),
          verdict.composedDetail(),
          verdict.pendingVerificationCount(),
          verdict);
    }
  }
}
