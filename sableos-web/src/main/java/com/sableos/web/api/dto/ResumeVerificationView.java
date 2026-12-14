package com.sableos.web.api.dto;

import java.util.List;

/**
 * 一次恢复前核对的只读视图（058）。
 *
 * <p>它回答「如果现在发起恢复，会不会被拦下、为什么、要核对什么」：{@code passed} 与 {@code reasonCode} 给出结论，{@code checks} 给出逐项明细，
 * {@code unconfirmedToolCalls} 列出恢复时会被补中断说明的调用。视图<b>不含</b>文件内容、工具参数或原任务原文——核对证据只在服务端使用，
 * 对外只给固定短语与标识。
 *
 * @param runId 运行标识
 * @param sessionId 所属会话
 * @param profileName Agent 名（运行行缺失时可空）
 * @param resumable 057 的可恢复状态（{@code UNKNOWN} / {@code NOT_RESUMABLE} / {@code INVALID}）
 * @param passed 本次核对是否通过
 * @param reasonCode 未通过时的稳定原因码（通过时为 null）
 * @param explanation 未通过的原因（通过时为 null）
 * @param impactScope 影响范围（通过时为 null）
 * @param remediation 核对方法（通过时为 null）
 * @param pendingVerificationCount 待人工核对的在外操作数
 * @param checks 逐项检查明细
 * @param verifiedToolCalls 经现场证据核实「已生效」的调用（恢复时按已确认处理、不重放）
 * @param unconfirmedToolCalls 缺结果的调用（恢复时在模型可见副本里补中断说明）
 */
public record ResumeVerificationView(
    String runId,
    String sessionId,
    String profileName,
    String resumable,
    boolean passed,
    String reasonCode,
    String explanation,
    String impactScope,
    String remediation,
    int pendingVerificationCount,
    List<CheckView> checks,
    List<String> verifiedToolCalls,
    List<String> unconfirmedToolCalls) {

  public ResumeVerificationView {
    checks = checks == null ? List.of() : List.copyOf(checks);
    verifiedToolCalls = verifiedToolCalls == null ? List.of() : List.copyOf(verifiedToolCalls);
    unconfirmedToolCalls =
        unconfirmedToolCalls == null ? List.of() : List.copyOf(unconfirmedToolCalls);
  }

  /**
   * 一项检查的明细。
   *
   * @param name 检查名（固定短语）
   * @param status {@code PASS} / {@code BLOCKED} / {@code SKIPPED}
   * @param detail 跳过原因或拦截原因码（通过时为 null）
   */
  public record CheckView(String name, String status, String detail) {}
}
