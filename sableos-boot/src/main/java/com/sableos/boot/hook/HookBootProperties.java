package com.sableos.boot.hook;

import com.sableos.core.hook.HookEngineProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 029 生命周期 Hook 的装配配置（{@code sableos.hooks.*}）。
 *
 * <p>字段与 {@link HookEngineProperties} 一一对应；缺省值与契约 {@code
 * specs/029-runtime-lifecycle-hooks/contracts/hooks-admin-api.md} §4 一致。 绑定后由 {@link
 * #toEngineProperties()} 折叠为不可变快照，运行期只读。
 */
@ConfigurationProperties(prefix = "sableos.hooks")
public record HookBootProperties(
    @DefaultValue("true") boolean enabled,
    @DefaultValue("2000") int defaultPreToolTimeoutMs,
    @DefaultValue("10000") int maxPreToolTimeoutMs,
    @DefaultValue("3000") int defaultPostHookTimeoutMs,
    @DefaultValue("15000") int maxPostHookTimeoutMs,
    @DefaultValue("8") int maxConcurrentPostHooks,
    @DefaultValue("500") int dispatchAcquireTimeoutMs,
    @DefaultValue("32") int maxRulesPerPoint,
    @DefaultValue("240") int maxInputPreviewChars,
    @DefaultValue("2048") int maxRegexInputChars,
    @DefaultValue("SIMULATE") HookEngineProperties.PreflightOutboundMode preflightOutboundMode) {

  /** 折叠为引擎配置快照。 */
  public HookEngineProperties toEngineProperties() {
    return new HookEngineProperties(
        enabled,
        defaultPreToolTimeoutMs,
        maxPreToolTimeoutMs,
        defaultPostHookTimeoutMs,
        maxPostHookTimeoutMs,
        maxConcurrentPostHooks,
        dispatchAcquireTimeoutMs,
        maxRulesPerPoint,
        maxInputPreviewChars,
        maxRegexInputChars,
        preflightOutboundMode);
  }
}
