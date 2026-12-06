package com.sableos.core.hook;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.run.RunEvent;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.tool.SideEffectClass;
import com.sableos.core.tool.ToolExecutionMode;
import com.sableos.core.tool.ToolResult;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 把工具入参、工具结果与运行终态投影为安全 {@link HookContext}（research D-06）。
 *
 * <p>投影规则：先剔除不可见键与敏感键，再按规则声明的 {@code allowedInputFields} 白名单过滤字段值， 保留值经 {@link
 * SensitiveDataSanitizer} 脱敏、CRLF 净化与长度截断；Hook 处理器永不接触原始对象。
 */
@SuppressFBWarnings(
    value = "EI_EXPOSE_REP2",
    justification = "确认误报：SensitiveDataSanitizer 与配置是不可变注入协作者，本类不返回它们。")
public final class HookContextProjector {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final int MAX_FIELD_CHARS = 512;
  private static final int MAX_REASON_CHARS = 512;
  private static final String INTERNAL_KEY_PREFIX = "_";

  private static final List<String> SENSITIVE_KEYWORDS =
      List.of(
          "secret",
          "token",
          "password",
          "passwd",
          "pwd",
          "apikey",
          "api_key",
          "authorization",
          "auth",
          "cookie",
          "credential",
          "private_key",
          "access_key",
          "bearer");

  private final SensitiveDataSanitizer sanitizer;
  private final HookEngineProperties properties;

  public HookContextProjector(SensitiveDataSanitizer sanitizer, HookEngineProperties properties) {
    this.sanitizer = sanitizer == null ? new SensitiveDataSanitizer(List.of()) : sanitizer;
    this.properties = properties == null ? HookEngineProperties.defaults() : properties;
  }

  /** 投影 {@code PRE_TOOL} 输入。 */
  public HookContext projectPreTool(
      HookRule rule,
      String eventId,
      String runId,
      String sessionId,
      String traceId,
      String profileName,
      RunMode runMode,
      Instant timestamp,
      String toolCallId,
      String toolName,
      SideEffectClass sideEffectClass,
      String rawArgumentsJson) {
    List<String> allowedFields = rule == null ? List.of() : rule.allowedInputFields();
    Projection projection = projectArguments(allowedFields, rawArgumentsJson);
    return new HookContext(
        eventId,
        HookPoint.PRE_TOOL,
        runId,
        sessionId,
        traceId,
        profileName,
        runMode,
        timestamp,
        toolCallId,
        toolName,
        sideEffectClass,
        projection.keys(),
        projection.values(),
        projection.preview(),
        projection.redacted(),
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null);
  }

  /** 投影 {@code POST_TOOL} 实际结果。 */
  public HookContext projectPostTool(
      String eventId,
      String runId,
      String sessionId,
      String traceId,
      String profileName,
      RunMode runMode,
      Instant timestamp,
      String toolCallId,
      String toolName,
      SideEffectClass sideEffectClass,
      ToolExecutionMode executionMode,
      ToolResult actualResult,
      long toolDurationMs) {
    SensitiveDataSanitizer.ToolResultSummary summary =
        sanitizer.summarizeToolResult(toolName, actualResult);
    String errorSummary = null;
    if (actualResult != null && !actualResult.success()) {
      errorSummary = safeReason(actualResult.errorMessage());
    }
    return new HookContext(
        eventId,
        HookPoint.POST_TOOL,
        runId,
        sessionId,
        traceId,
        profileName,
        runMode,
        timestamp,
        toolCallId,
        toolName,
        sideEffectClass,
        List.of(),
        Map.of(),
        null,
        false,
        actualResult != null && actualResult.success(),
        toolDurationMs,
        executionMode,
        normalizeCrlf(summary.summary()),
        summary.truncated(),
        summary.redacted(),
        null,
        null,
        null,
        null,
        errorSummary);
  }

  /** 投影 {@code RUN_END} 已确定终态。 */
  public HookContext projectRunEnd(
      String eventId, RunRecord terminalRun, RunEvent terminalEvent, String traceId) {
    Instant finishedAt =
        terminalRun.finishedAt() != null
            ? terminalRun.finishedAt()
            : (terminalEvent == null ? null : terminalEvent.timestamp());
    return new HookContext(
        eventId,
        HookPoint.RUN_END,
        terminalRun.runId(),
        terminalRun.sessionId(),
        traceId,
        safeName(terminalRun.profileName()),
        terminalRun.mode() == null ? RunMode.NORMAL : terminalRun.mode(),
        Instant.now(),
        null,
        null,
        null,
        List.of(),
        Map.of(),
        null,
        false,
        null,
        null,
        null,
        null,
        null,
        null,
        terminalRun.status(),
        safeReason(terminalRun.terminalReason()),
        terminalRun.partialOutputIncomplete(),
        finishedAt,
        safeReason(terminalRun.errorMessage()));
  }

  private Projection projectArguments(List<String> allowedFields, String rawArgumentsJson) {
    List<String> allowed = (allowedFields == null) ? List.of() : allowedFields;
    JsonNode node = parse(rawArgumentsJson);
    if (node == null || !node.isObject()) {
      return new Projection(
          List.of(), Map.of(), "", rawArgumentsJson != null && !rawArgumentsJson.isBlank());
    }
    List<String> keys = new ArrayList<>();
    Map<String, String> projected = new LinkedHashMap<>();
    boolean redacted = false;
    for (Map.Entry<String, JsonNode> entry : node.properties()) {
      String key = entry.getKey();
      if (isHiddenKey(key)) {
        redacted = true;
        continue;
      }
      keys.add(key);
      if (!allowed.contains(key)) {
        if (!allowed.isEmpty()) {
          redacted = true;
        }
        continue;
      }
      String value = valueOf(entry.getValue());
      SensitiveDataSanitizer.SanitizeResult sanitized = sanitizer.sanitize(value);
      if (sanitized.redacted()) {
        redacted = true;
      }
      projected.put(key, truncate(normalizeCrlf(sanitized.text()), MAX_FIELD_CHARS));
    }
    if (allowed.isEmpty() && !keys.isEmpty()) {
      redacted = true;
    }
    String preview = preview(keys, projected, allowed.isEmpty());
    return new Projection(List.copyOf(keys), Map.copyOf(projected), preview, redacted);
  }

  private String preview(List<String> keys, Map<String, String> projected, boolean keysOnly) {
    StringBuilder builder = new StringBuilder();
    for (String key : keys) {
      if (builder.length() > 0) {
        builder.append(' ');
      }
      builder.append(key);
      if (!keysOnly && projected.containsKey(key)) {
        builder.append('=').append(projected.get(key));
      }
    }
    String sanitized = sanitizer.sanitize(builder.toString()).text();
    return truncate(normalizeCrlf(sanitized), properties.maxInputPreviewChars());
  }

  private static JsonNode parse(String rawArgumentsJson) {
    if (rawArgumentsJson == null || rawArgumentsJson.isBlank()) {
      return null;
    }
    try {
      return MAPPER.readTree(rawArgumentsJson);
    } catch (JsonProcessingException ignored) {
      return null;
    }
  }

  private static String valueOf(JsonNode node) {
    if (node == null || node.isNull()) {
      return "null";
    }
    return node.isValueNode() ? node.asText() : node.toString();
  }

  private static boolean isHiddenKey(String key) {
    if (key == null || key.isEmpty()) {
      return true;
    }
    if (key.startsWith(INTERNAL_KEY_PREFIX)) {
      return true;
    }
    String lower = key.toLowerCase(java.util.Locale.ROOT);
    for (String keyword : SENSITIVE_KEYWORDS) {
      if (lower.contains(keyword)) {
        return true;
      }
    }
    return false;
  }

  /** 失败原因 / 终态原因可能带工具 stderr、连接串或凭据，必须先脱敏再截断。 */
  private String safeReason(String value) {
    if (value == null) {
      return null;
    }
    String sanitized = sanitizer.sanitize(value).text();
    return truncate(normalizeCrlf(sanitized), MAX_REASON_CHARS);
  }

  /** CRLF 净化（保持 replaceAll 字面形态，满足 findsecbugs 的写法要求）。 */
  private static String normalizeCrlf(String value) {
    return value == null ? null : value.replaceAll("[\r\n]", "_");
  }

  private static String truncate(String value, int max) {
    if (value == null || value.length() <= max) {
      return value;
    }
    return value.substring(0, max);
  }

  private static String safeName(String value) {
    return (value == null || value.isBlank()) ? "unknown" : value;
  }

  private record Projection(
      List<String> keys, Map<String, String> values, String preview, boolean redacted) {}
}
