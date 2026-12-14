package com.sableos.core.checkpoint.verify;

import com.sableos.core.checkpoint.ToolActionState;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.List;
import java.util.Set;

/**
 * 恢复前现场核对的结论（058）。
 *
 * <p>{@link Pass} 表示可以继续，并带出「哪些调用已被核实」与「哪些调用缺结果」——前者用于重放拦截，后者用于向模型补中断说明。 {@link Blocked}
 * 带齐原因码、解释、影响范围与核对方法，恢复入口据此拒绝并让用户知道下一步做什么。
 */
public sealed interface ResumeVerdict permits ResumeVerdict.Pass, ResumeVerdict.Blocked {

  /** 逐项检查明细（固定短语，不含原文）。 */
  List<VerifierCheck> checks();

  /** 需要人工核对的在外操作数（通过时也如实给出）。 */
  int pendingVerificationCount();

  /**
   * 通过。
   *
   * @param checks 逐项检查明细
   * @param pendingVerificationCount 待人工核对的操作数（纯只读中断时为 0）
   * @param verifiedCalls 已核实「确实已生效」的调用（恢复时按已确认处理，不重放）
   * @param unconfirmedToolCallIds 缺结果的调用标识（恢复时在模型可见副本里补中断说明）
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "确认误报：两个集合字段在紧凑构造器里经 List.copyOf / Set.copyOf 变成不可变视图。" + "撤销条件：任一处改成直接存参数集合。")
  record Pass(
      List<VerifierCheck> checks,
      int pendingVerificationCount,
      List<ToolActionState> verifiedCalls,
      Set<String> unconfirmedToolCallIds)
      implements ResumeVerdict {

    public Pass {
      checks = checks == null ? List.of() : List.copyOf(checks);
      verifiedCalls = verifiedCalls == null ? List.of() : List.copyOf(verifiedCalls);
      unconfirmedToolCallIds =
          unconfirmedToolCallIds == null ? Set.of() : Set.copyOf(unconfirmedToolCallIds);
    }
  }

  /**
   * 拦截。
   *
   * @param reasonCode 稳定原因码
   * @param explanation 为什么不能恢复
   * @param impactScope 影响范围
   * @param remediation 核对方法
   * @param checks 逐项检查明细（含拦截项与已通过项）
   * @param pendingVerificationCount 待人工核对的操作数
   */
  record Blocked(
      String reasonCode,
      String explanation,
      String impactScope,
      String remediation,
      List<VerifierCheck> checks,
      int pendingVerificationCount)
      implements ResumeVerdict {

    public Blocked {
      checks = checks == null ? List.of() : List.copyOf(checks);
    }

    /** 由一条拦截结论构造。 */
    public static Blocked of(
        ResumeBlockage blockage, List<VerifierCheck> checks, int pendingVerificationCount) {
      return new Blocked(
          blockage.reasonCode(),
          blockage.explanation(),
          blockage.impactScope(),
          blockage.remediation(),
          checks,
          pendingVerificationCount);
    }

    /** 组合成单行说明（CLI / 日志用）；五段信息不丢，但压在一行里。 */
    public String composedDetail() {
      return explanation + "；影响范围：" + impactScope + "；核对方法：" + remediation;
    }
  }
}
