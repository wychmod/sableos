package com.sableos.core.hook;

import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunStatus;
import com.sableos.core.security.SensitiveDataSanitizer;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * {@code NOTIFY_CHANNEL} 处理器：正常模式委派 {@link HookNotifyDispatcher}；试跑模式按配置模拟或跳过。
 *
 * <p>三重硬前提：规则显式确认 {@code allowExternalSideEffect=true}；实现侧先过沙箱再发送； {@link RunMode#PREFLIGHT} 下绝不调用
 * dispatcher。
 */
@SuppressFBWarnings(
    value = "EI_EXPOSE_REP2",
    justification = "确认误报：dispatcher 与 sanitizer 是注入的共享协作者，本类不返回它们。")
public final class NotifyChannelHookHandler implements HookActionHandler {

  private static final Pattern CHANNEL_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");
  private static final int MAX_MESSAGE_CHARS = 2000;
  private static final int MAX_TITLE_PREFIX_CHARS = 64;
  private static final String CONFIG_CHANNEL_NAME = "channelName";
  private static final String CONFIG_ONLY_ON_FAILURE = "onlyOnFailure";
  private static final String CONFIG_TITLE_PREFIX = "titlePrefix";

  private final HookNotifyDispatcher dispatcher;
  private final HookEngineProperties properties;
  private final SensitiveDataSanitizer sanitizer;

  public NotifyChannelHookHandler(
      HookNotifyDispatcher dispatcher,
      HookEngineProperties properties,
      SensitiveDataSanitizer sanitizer) {
    this.dispatcher = dispatcher;
    this.properties = properties == null ? HookEngineProperties.defaults() : properties;
    this.sanitizer =
        sanitizer == null ? new SensitiveDataSanitizer(java.util.List.of()) : sanitizer;
  }

  @Override
  public HookActionType actionType() {
    return HookActionType.NOTIFY_CHANNEL;
  }

  @Override
  public HandlerOutcome execute(HookRule rule, HookContext context) {
    Map<String, Object> config = rule == null ? Map.of() : rule.actionConfig();
    String channelName = text(config.get(CONFIG_CHANNEL_NAME));
    if (channelName == null || !CHANNEL_PATTERN.matcher(channelName).matches()) {
      return failed("NOTIFY_CHANNEL 未配置合法的 channelName");
    }
    if (rule == null || !rule.allowExternalSideEffect()) {
      return failed("外发型通知 Hook 未显式确认 allowExternalSideEffect=true");
    }
    if (onlyOnFailure(config) && !isFailure(context)) {
      return new HandlerOutcome(
          null, HookExecutionStatus.SKIPPED, HookExecutionMode.SKIPPED, "条件不触发，已跳过外发");
    }
    if (context.runMode() == RunMode.PREFLIGHT) {
      return preflightOutcome(channelName);
    }
    if (dispatcher == null) {
      return failed("未配置 HookNotifyDispatcher，无法外发：" + channelName);
    }
    String message = message(rule, context, config);
    try {
      dispatcher.dispatch(channelName, message);
      return new HandlerOutcome(
          null, HookExecutionStatus.SUCCEEDED, HookExecutionMode.REAL, "已发送通知：" + channelName);
    } catch (HookNotifyDispatcher.HookSandboxViolationException denied) {
      return new HandlerOutcome(
          null,
          HookExecutionStatus.SANDBOX_DENIED,
          HookExecutionMode.REAL,
          "外发目标未通过沙箱白名单：" + channelName);
    } catch (IllegalArgumentException missing) {
      return failed("通知渠道不存在或不可用：" + channelName);
    } catch (RuntimeException failure) {
      return failed("外发通知失败：" + channelName + " " + failure.getMessage());
    }
  }

  private HandlerOutcome preflightOutcome(String channelName) {
    if (properties.preflightOutboundMode() == HookEngineProperties.PreflightOutboundMode.SKIP) {
      return new HandlerOutcome(
          null,
          HookExecutionStatus.SKIPPED,
          HookExecutionMode.SKIPPED,
          "PREFLIGHT 模式已跳过外发：channel=" + channelName);
    }
    return new HandlerOutcome(
        null,
        HookExecutionStatus.SIMULATED,
        HookExecutionMode.SIMULATED,
        "PREFLIGHT 模式已模拟外发：channel=" + channelName);
  }

  private static boolean onlyOnFailure(Map<String, Object> config) {
    Object value = config.get(CONFIG_ONLY_ON_FAILURE);
    if (value instanceof Boolean flag) {
      return flag;
    }
    return value != null && Boolean.parseBoolean(value.toString());
  }

  private static boolean isFailure(HookContext context) {
    if (context.hookPoint() == HookPoint.POST_TOOL) {
      return Boolean.FALSE.equals(context.toolSuccess());
    }
    if (context.hookPoint() == HookPoint.RUN_END) {
      return context.terminalStatus() != null && context.terminalStatus() != RunStatus.COMPLETED;
    }
    return false;
  }

  private String message(HookRule rule, HookContext context, Map<String, Object> config) {
    StringBuilder builder = new StringBuilder();
    String prefix = text(config.get(CONFIG_TITLE_PREFIX));
    if (prefix != null && !prefix.isBlank() && prefix.length() <= MAX_TITLE_PREFIX_CHARS) {
      builder.append(prefix).append(' ');
    }
    builder.append("event=").append(context.eventId());
    builder.append(" hook=").append(rule.name());
    appendIfPresent(builder, "tool", context.toolName());
    appendIfPresent(
        builder,
        "terminal",
        context.terminalStatus() == null ? null : context.terminalStatus().name());
    appendIfPresent(builder, "result", context.resultSummary());
    appendIfPresent(builder, "reason", context.terminalReason());
    appendIfPresent(builder, "error", context.errorSummary());
    String sanitized = sanitizer.sanitizeForLog(builder.toString());
    return sanitized.length() > MAX_MESSAGE_CHARS
        ? sanitized.substring(0, MAX_MESSAGE_CHARS)
        : sanitized;
  }

  private static void appendIfPresent(StringBuilder builder, String key, String value) {
    if (value != null && !value.isBlank()) {
      builder.append(' ').append(key).append('=').append(value);
    }
  }

  private static HandlerOutcome failed(String reason) {
    return new HandlerOutcome(null, HookExecutionStatus.FAILED, HookExecutionMode.REAL, reason);
  }

  private static String text(Object value) {
    return value == null ? null : value.toString();
  }
}
