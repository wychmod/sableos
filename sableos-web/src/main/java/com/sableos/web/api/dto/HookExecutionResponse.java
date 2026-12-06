package com.sableos.web.api.dto;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.hook.HookExecutionRecord;
import com.sableos.core.hook.HookPoint;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 运行 Hook 审计记录响应视图（029）。
 *
 * <p>{@code inputSummary} 由 {@code hook_executions.input_summary_json} 解析而来；解析失败返回 {@code null}，
 * 绝不回显原始未净化 JSON 串。
 */
public record HookExecutionResponse(
    Long id,
    String hookId,
    String hookName,
    HookPoint hookPoint,
    String actionType,
    String eventId,
    String runId,
    String sessionId,
    String toolCallId,
    String toolName,
    String profileName,
    String runMode,
    int executionOrder,
    String decision,
    String status,
    String executionMode,
    String reason,
    Object inputSummary,
    long durationMs,
    String traceId,
    String createdAt,
    String finishedAt) {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  /** 从审计记录投影为安全响应视图。 */
  public static HookExecutionResponse from(HookExecutionRecord record) {
    return new HookExecutionResponse(
        record.id(),
        clean(record.hookId()),
        clean(record.hookName()),
        record.hookPoint(),
        record.actionType() == null ? null : record.actionType().name(),
        clean(record.eventId()),
        clean(record.runId()),
        clean(record.sessionId()),
        clean(record.toolCallId()),
        clean(record.toolName()),
        clean(record.profileName()),
        record.runMode() == null ? null : record.runMode().name(),
        record.executionOrder(),
        record.decision() == null ? null : record.decision().name(),
        record.status() == null ? null : record.status().name(),
        record.executionMode() == null ? null : record.executionMode().name(),
        clean(record.reason()),
        summary(record.inputSummaryJson()),
        record.durationMs(),
        clean(record.traceId()),
        text(record.createdAt()),
        text(record.finishedAt()));
  }

  private static Object summary(String json) {
    if (json == null || json.isBlank()) {
      return null;
    }
    try {
      return safeJson(MAPPER.readTree(json));
    } catch (JsonProcessingException invalidJson) {
      return null;
    }
  }

  private static Object safeJson(JsonNode node) {
    if (node == null || node.isNull() || node.isMissingNode()) {
      return null;
    }
    if (node.isObject()) {
      Map<String, Object> object = new LinkedHashMap<>();
      Iterator<String> names = node.fieldNames();
      while (names.hasNext()) {
        String name = names.next();
        object.put(clean(name), safeJson(node.get(name)));
      }
      return object;
    }
    if (node.isArray()) {
      List<Object> array = new ArrayList<>(node.size());
      node.forEach(item -> array.add(safeJson(item)));
      return array;
    }
    if (node.isTextual()) {
      return clean(node.asText());
    }
    if (node.isFloatingPointNumber()) {
      return node.doubleValue();
    }
    if (node.isIntegralNumber()) {
      return node.longValue();
    }
    if (node.isBoolean()) {
      return node.booleanValue();
    }
    return clean(node.asText());
  }

  private static String text(Instant instant) {
    return instant == null ? null : instant.toString();
  }

  /** CRLF 净化（保持 replaceAll 字面形态，findsecbugs 只认这种写法）。 */
  private static String clean(String value) {
    return value == null ? null : value.replaceAll("[\r\n]", "_");
  }
}
