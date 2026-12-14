package com.sableos.core.checkpoint;

import com.sableos.core.checkpoint.verify.ResumeVerdict;
import com.sableos.core.checkpoint.verify.ResumeVerifier;

/**
 * 058 的恢复前校验：用真实现场核对替换 057 的占位实现。
 *
 * <p>它仍然实现同一个 {@link ResumePreflight} 端口——恢复编排、CLI 拒绝路径与既有测试全部零改动，只是判定强度变了。 057 的 {@link
 * DefaultResumePreflight} 保留为「未装配核对实现」时的回落（轻量上下文与单测），**它不再被生产装配使用**。
 */
public final class VerifyingResumePreflight implements ResumePreflight {

  private final ResumeVerifier verifier;

  public VerifyingResumePreflight(ResumeVerifier verifier) {
    this.verifier = verifier;
  }

  @Override
  public Decision check(ResumeContext context) {
    if (verifier == null) {
      return Decision.blocked(
          com.sableos.core.checkpoint.verify.ResumeReasonCodes.RESUME_UNAVAILABLE,
          "本次部署未启用恢复前核对，无法确认现场，已暂停恢复",
          0);
    }
    ResumeVerdict verdict = verifier.verify(context);
    if (verdict instanceof ResumeVerdict.Pass pass) {
      return Decision.pass(pass);
    }
    return Decision.blocked((ResumeVerdict.Blocked) verdict);
  }
}
