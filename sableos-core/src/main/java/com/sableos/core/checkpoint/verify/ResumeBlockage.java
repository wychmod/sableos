package com.sableos.core.checkpoint.verify;

/**
 * 一条拦截结论（058）：为什么不能恢复、影响了什么、用户该怎么核对。
 *
 * <p>三个字段都是<b>固定短语 + 稳定原因码</b>，不复述文件内容、工具参数或凭据原文。恢复被拦下时三样一起展示， 用户才知道「该去核对什么」，而不是只看到一句「不能恢复」。
 *
 * @param reasonCode 稳定原因码（见 {@link ResumeReasonCodes}）
 * @param explanation 为什么不能恢复（一句话）
 * @param impactScope 影响范围（哪些任务 / 副作用可能已发生）
 * @param remediation 核对方法（用户下一步该做什么）
 */
public record ResumeBlockage(
    String reasonCode, String explanation, String impactScope, String remediation) {

  public ResumeBlockage {
    reasonCode = reasonCode == null ? ResumeReasonCodes.VERIFIER_ERROR : reasonCode;
    explanation = explanation == null ? "现场核对未通过" : explanation;
    impactScope = impactScope == null ? "本次恢复已暂停，未执行任何工具" : impactScope;
    remediation = remediation == null ? "核对现场后重新执行恢复" : remediation;
  }
}
