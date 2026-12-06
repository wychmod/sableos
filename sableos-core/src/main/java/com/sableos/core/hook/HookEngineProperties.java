package com.sableos.core.hook;

/**
 * Hook 引擎配置快照：超时上限、并发度、输入预览与正则输入上限、试跑外发策略。
 *
 * @param enabled 全局开关；false 时跳过全部 Hook 评估与分发
 * @param defaultPreToolTimeoutMs {@code PRE_TOOL} 规则缺省超时
 * @param maxPreToolTimeoutMs {@code PRE_TOOL} 单条规则硬超时封顶
 * @param defaultPostHookTimeoutMs {@code POST_TOOL} / {@code RUN_END} 规则缺省超时
 * @param maxPostHookTimeoutMs {@code POST_TOOL} / {@code RUN_END} 单条规则硬超时封顶
 * @param maxConcurrentPostHooks 后置虚拟线程执行器的有界信号量配额
 * @param dispatchAcquireTimeoutMs 后置 Hook 获取并发配额的最长等待
 * @param maxRulesPerPoint 每个节点参与评估的规则数量上限
 * @param maxInputPreviewChars {@code HookContext} 摘要预览截断上限
 * @param maxRegexInputChars {@code RULE_VALIDATE} 正则匹配单字段输入最大字符数
 * @param preflightOutboundMode 试跑模式下 {@code NOTIFY_CHANNEL} 的行为
 */
public record HookEngineProperties(
    boolean enabled,
    int defaultPreToolTimeoutMs,
    int maxPreToolTimeoutMs,
    int defaultPostHookTimeoutMs,
    int maxPostHookTimeoutMs,
    int maxConcurrentPostHooks,
    int dispatchAcquireTimeoutMs,
    int maxRulesPerPoint,
    int maxInputPreviewChars,
    int maxRegexInputChars,
    PreflightOutboundMode preflightOutboundMode) {

  /** 试跑模式下外发型 Hook 的行为。 */
  public enum PreflightOutboundMode {
    /** 记录模拟状态，正式渠道零投递。 */
    SIMULATE,
    /** 记录跳过状态，正式渠道零投递。 */
    SKIP
  }

  public HookEngineProperties {
    if (defaultPreToolTimeoutMs <= 0) {
      defaultPreToolTimeoutMs = 2000;
    }
    if (maxPreToolTimeoutMs <= 0) {
      maxPreToolTimeoutMs = 10000;
    }
    if (maxPreToolTimeoutMs < defaultPreToolTimeoutMs) {
      maxPreToolTimeoutMs = defaultPreToolTimeoutMs;
    }
    if (defaultPostHookTimeoutMs <= 0) {
      defaultPostHookTimeoutMs = 3000;
    }
    if (maxPostHookTimeoutMs <= 0) {
      maxPostHookTimeoutMs = 15000;
    }
    if (maxPostHookTimeoutMs < defaultPostHookTimeoutMs) {
      maxPostHookTimeoutMs = defaultPostHookTimeoutMs;
    }
    if (maxConcurrentPostHooks < 1) {
      maxConcurrentPostHooks = 8;
    }
    if (dispatchAcquireTimeoutMs < 0) {
      dispatchAcquireTimeoutMs = 500;
    }
    if (maxRulesPerPoint < 1) {
      maxRulesPerPoint = 32;
    }
    if (maxInputPreviewChars < 1) {
      maxInputPreviewChars = 240;
    }
    if (maxRegexInputChars < 1) {
      maxRegexInputChars = 2048;
    }
    if (preflightOutboundMode == null) {
      preflightOutboundMode = PreflightOutboundMode.SIMULATE;
    }
  }

  /** 计划默认值。 */
  public static HookEngineProperties defaults() {
    return new HookEngineProperties(
        true, 2000, 10000, 3000, 15000, 8, 500, 32, 240, 2048, PreflightOutboundMode.SIMULATE);
  }

  /** {@code PRE_TOOL} 单条规则的有效超时上限。 */
  public int capPreToolTimeout(int ruleTimeoutMs) {
    int requested = ruleTimeoutMs > 0 ? ruleTimeoutMs : defaultPreToolTimeoutMs;
    return Math.max(1, Math.min(requested, maxPreToolTimeoutMs));
  }

  /** 后置单条规则的有效超时上限。 */
  public int capPostHookTimeout(int ruleTimeoutMs) {
    int requested = ruleTimeoutMs > 0 ? ruleTimeoutMs : defaultPostHookTimeoutMs;
    return Math.max(1, Math.min(requested, maxPostHookTimeoutMs));
  }
}
