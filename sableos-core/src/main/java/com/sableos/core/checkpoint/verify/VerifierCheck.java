package com.sableos.core.checkpoint.verify;

/**
 * 单项现场核对的结论（058）。
 *
 * <p>把「哪一项检查、什么结论、看到了什么」逐条暴露出来：恢复被拦下时，用户看到的是<b>具体哪一项</b>不通过，而不是一句笼统的「不能恢复」。
 * 明细只放判定结论与固定短语，不复述文件内容、凭据或参数原文。
 *
 * @param name 检查名（固定短语，如「快照完整性」）
 * @param status 结论
 * @param detail 结论说明（固定短语 + 原因码，不含用户可控原文）
 */
public record VerifierCheck(String name, Status status, String detail) {

  /** 单项检查的结论。 */
  public enum Status {
    /** 通过。 */
    PASS,
    /** 拦截：恢复不得继续。 */
    BLOCKED,
    /** 跳过：本次装配没有该检查所需的端口（轻量上下文），不构成通过证据。 */
    SKIPPED
  }
}
