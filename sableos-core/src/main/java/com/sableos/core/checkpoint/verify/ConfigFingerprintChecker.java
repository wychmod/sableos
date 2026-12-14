package com.sableos.core.checkpoint.verify;

import com.sableos.core.checkpoint.CheckpointPayload;
import com.sableos.core.checkpoint.ConfigFingerprint;

/**
 * Agent 定义与模型配置是否与快照一致（058 检查 3）。
 *
 * <p>指纹按「换了它就会改变运行行为」的字段规范化计算（见 {@link ConfigFingerprint}）。<b>旧快照没有指纹时按「无从比较」跳过</b>： 057
 * 之前的快照里根本没有这个字段，把它判成「配置变了」会让所有老快照都无法恢复，属于误报。
 */
public final class ConfigFingerprintChecker implements VerificationChecker {

  @Override
  public String name() {
    return "Agent 与模型配置";
  }

  @Override
  public CheckOutcome check(VerificationFacts facts) {
    if (facts.profile() == null) {
      // Agent 不存在已由权限检查拦下（同样是「配置不可用」），这里不重复报告。
      return CheckOutcome.ok();
    }
    CheckpointPayload payload = facts.resume() == null ? null : facts.resume().payload();
    String recorded = payload == null ? null : payload.configFingerprint();
    if (recorded == null || recorded.isBlank()) {
      return CheckOutcome.skipped("快照未记录配置指纹（057 之前的快照），无法比较配置是否变化");
    }
    String current = ConfigFingerprint.of(facts.profile());
    if (!recorded.equals(current)) {
      return CheckOutcome.blocked(
          ResumeReasonCodes.CONFIG_CHANGED,
          "Agent 定义或模型配置与快照不一致",
          "恢复会按新的配置继续，而快照里的进度是按旧配置产生的",
          "核对 Agent 的 AGENT.md 与模型配置；确认无误后重新发起恢复，或改用新一轮对话");
    }
    return CheckOutcome.ok();
  }
}
