package com.sableos.core.checkpoint;

/**
 * 默认的恢复前校验：<b>全部通过</b>（057）。
 *
 * <p>这是 058 的占位实现，只做两件本 feature 能确证的事：
 *
 * <ol>
 *   <li>最新快照存在且可恢复（{@link ResumeState#UNKNOWN}）；{@code NOT_RESUMABLE} / {@code INVALID}
 *       一律拦下——它们不是「核对不足」， 而是「本来就不该恢复」。
 *   <li>载荷可解析；不可解析时无法知道「恢复了要接着做什么」，同样拦下。
 * </ol>
 *
 * <p>除此之外不做任何现场判定（版本漂移、权限、工作目录、Git 提交全部留给 058）。这样今天恢复链路可跑通，而 058 换实现时不需要改动 本类之外的任何代码。
 */
public final class DefaultResumePreflight implements ResumePreflight {

  /** 快照不存在（运行从未写过快照）。 */
  public static final String REASON_NO_CHECKPOINT = "RESUME_NO_CHECKPOINT";

  /** 已有终态快照：任务已经结束，不提供恢复（重跑等于重复副作用）。 */
  public static final String REASON_NOT_RESUMABLE = "RESUME_NOT_RESUMABLE";

  /** 快照载荷不可解析：不知道恢复后要接着做什么。 */
  public static final String REASON_PAYLOAD_INVALID = "RESUME_PAYLOAD_INVALID";

  @Override
  public Decision check(ResumeContext context) {
    if (context == null || context.latest() == null) {
      return Decision.blocked(REASON_NO_CHECKPOINT, "找不到该运行的快照，无法恢复", 0);
    }
    if (context.state() != ResumeState.UNKNOWN) {
      return Decision.blocked(
          REASON_NOT_RESUMABLE,
          "该运行的进度已有确定结论（终态或不可识别），不提供断点恢复",
          context.pendingVerificationItems().size());
    }
    if (context.payload() == null) {
      return Decision.blocked(
          REASON_PAYLOAD_INVALID, "快照内容不可解析，无法确定恢复位置", context.pendingVerificationItems().size());
    }
    return Decision.pass(context.pendingVerificationItems().size());
  }
}
