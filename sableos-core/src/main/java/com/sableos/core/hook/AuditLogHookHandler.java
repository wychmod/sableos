package com.sableos.core.hook;

import com.sableos.core.security.SensitiveDataSanitizer;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@code AUDIT_LOG} 处理器：把净化后的 {@link HookContext} 摘要写入结构化 SLF4J 日志。
 *
 * <p>只写日志、不改变决定；{@code PRE_TOOL} 下恒返回 ALLOW，后置节点返回 null 决定。
 */
@SuppressFBWarnings(
    value = "EI_EXPOSE_REP2",
    justification = "确认误报：SensitiveDataSanitizer 是注入的共享协作者，本类不返回它。")
public final class AuditLogHookHandler implements HookActionHandler {

  private static final String DEFAULT_CATEGORY = "sableos.hook.audit";
  private static final String CONFIG_LOGGER_CATEGORY = "loggerCategory";
  private static final String CONFIG_LEVEL = "level";
  private static final String CONFIG_TAG = "tag";
  private static final String LEVEL_WARN = "WARN";
  private static final Pattern CATEGORY_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");
  private static final Pattern TAG_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");

  private final SensitiveDataSanitizer sanitizer;

  public AuditLogHookHandler(SensitiveDataSanitizer sanitizer) {
    this.sanitizer =
        sanitizer == null ? new SensitiveDataSanitizer(java.util.List.of()) : sanitizer;
  }

  @Override
  public HookActionType actionType() {
    return HookActionType.AUDIT_LOG;
  }

  @Override
  public HandlerOutcome execute(HookRule rule, HookContext context) {
    Map<String, Object> config = rule == null ? Map.of() : rule.actionConfig();
    String category = text(config.get(CONFIG_LOGGER_CATEGORY));
    if (category == null || !CATEGORY_PATTERN.matcher(category).matches()) {
      category = DEFAULT_CATEGORY;
    }
    String level = text(config.get(CONFIG_LEVEL));
    String tag = text(config.get(CONFIG_TAG));
    if (tag != null && !TAG_PATTERN.matcher(tag).matches()) {
      tag = null;
    }

    Logger logger = LoggerFactory.getLogger(category);
    String safeTag = safe(tag);
    String safeEvent = safe(context.eventId());
    String safePoint = safe(context.hookPoint() == null ? null : context.hookPoint().name());
    String safeRunId = safe(context.runId());
    String safeSessionId = safe(context.sessionId());
    String safeTool = safe(context.toolName());
    String safeStatus =
        safe(context.terminalStatus() == null ? null : context.terminalStatus().name());
    if (LEVEL_WARN.equals(level)) {
      logger.warn(
          "Hook 审计：tag={} eventId={} point={} runId={} sessionId={} toolName={} terminal={}",
          safeTag,
          safeEvent,
          safePoint,
          safeRunId,
          safeSessionId,
          safeTool,
          safeStatus);
    } else {
      logger.info(
          "Hook 审计：tag={} eventId={} point={} runId={} sessionId={} toolName={} terminal={}",
          safeTag,
          safeEvent,
          safePoint,
          safeRunId,
          safeSessionId,
          safeTool,
          safeStatus);
    }

    HookDecision decision = context.hookPoint() == HookPoint.PRE_TOOL ? HookDecision.ALLOW : null;
    return new HandlerOutcome(
        decision, HookExecutionStatus.SUCCEEDED, HookExecutionMode.REAL, "已记录审计日志");
  }

  private String safe(String value) {
    return sanitizer.sanitizeForLog(value);
  }

  private static String text(Object value) {
    return value == null ? null : value.toString();
  }
}
