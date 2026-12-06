package com.sableos.core.preflight;

/**
 * 试跑工具策略：按工具名与副作用类别裁决真实、模拟、跳过或拒绝。
 *
 * <p>只收窄授权，绝不放宽 021 授权、022 审批或 029 {@code PRE_TOOL} 的结论——这些闸口先于本策略执行。
 */
public interface PreflightPolicy {

  /** 生效策略标识（落 {@code policy_revision} 供对账）。 */
  String revision();

  /** 裁决一次工具调用。 */
  PreflightDecision decide(PreflightToolContext context);

  /**
   * 解析某逻辑渠道的隔离测试目标别名。
   *
   * @return 别名；未配置隔离映射时返回 null（调用方记模拟或明确失败）
   */
  default String targetAlias(String profileName, String channel) {
    return null;
  }
}
