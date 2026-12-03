package com.sableos.core.run;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一次运行里的一条进度事实。
 *
 * <p>负载允许空值（例如没有父运行时的 {@code parentRunId}），所以不用 {@code Map.copyOf}。返回的 Map 已不可变。
 */
@SuppressFBWarnings(
    value = "EI_EXPOSE_REP",
    justification = "payload 在紧凑构造器里复制成不可变 Map，访问器返回的是这份副本。")
public record RunEvent(
    String eventId,
    String runId,
    String sessionId,
    String traceId,
    long seq,
    RunEventType type,
    Instant timestamp,
    Map<String, Object> payload) {

  public RunEvent {
    payload = copyPayload(payload);
  }

  private static Map<String, Object> copyPayload(Map<String, Object> payload) {
    if (payload == null || payload.isEmpty()) {
      return Map.of();
    }
    return Collections.unmodifiableMap(new LinkedHashMap<>(payload));
  }
}
