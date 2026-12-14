package com.sableos.core.checkpoint.verify;

import com.sableos.core.checkpoint.ToolActionState;
import java.util.List;

/**
 * 单项检查的结论（058）。
 *
 * <p>三种形态互斥：通过（{@code blockage == null} 且 {@code skippedReason == null}）、跳过（本次装配没有该检查所需的端口）、
 * 拦截（{@code blockage != null}）。
 *
 * @param blockage 拦截结论；通过或跳过时为 null
 * @param verifiedCalls 经核对确认「已生效」的调用（文件写入证据匹配），恢复时按已确认处理、不重放
 * @param skippedReason 跳过原因（轻量上下文缺少端口时如实说明，绝不伪装成通过）
 */
public record CheckOutcome(
    ResumeBlockage blockage, List<ToolActionState> verifiedCalls, String skippedReason) {

  public CheckOutcome {
    verifiedCalls = verifiedCalls == null ? List.of() : List.copyOf(verifiedCalls);
  }

  /** 通过。 */
  public static CheckOutcome ok() {
    return new CheckOutcome(null, List.of(), null);
  }

  /** 通过，并给出被核实的调用。 */
  public static CheckOutcome ok(List<ToolActionState> verifiedCalls) {
    return new CheckOutcome(null, verifiedCalls, null);
  }

  /** 跳过：本部署没有该检查所需的证据源。 */
  public static CheckOutcome skipped(String reason) {
    return new CheckOutcome(null, List.of(), reason == null ? "未装配该检查所需的证据源" : reason);
  }

  /** 拦截。 */
  public static CheckOutcome blocked(ResumeBlockage blockage) {
    return new CheckOutcome(blockage, List.of(), null);
  }

  /** 拦截（快捷构造）。 */
  public static CheckOutcome blocked(
      String reasonCode, String explanation, String impactScope, String remediation) {
    return blocked(new ResumeBlockage(reasonCode, explanation, impactScope, remediation));
  }

  /** 是否通过（含跳过）。 */
  public boolean passed() {
    return blockage == null;
  }

  /** 是否跳过。 */
  public boolean skipped() {
    return blockage == null && skippedReason != null;
  }
}
