package com.sableos.core.hook;

import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunStatus;
import com.sableos.core.tool.SideEffectClass;
import com.sableos.core.tool.ToolExecutionMode;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 传递给 Hook 处理器的唯一输入载体（FR-006）。
 *
 * <p>只包含经白名单投影与 {@code SensitiveDataSanitizer} 脱敏/CRLF 净化后的安全摘要和必要标识； 严禁携带原始 Session、原始 Profile
 * 凭据、原始未筛选工具入参或原始工具输出。
 */
public record HookContext(
    String eventId,
    HookPoint hookPoint,
    String runId,
    String sessionId,
    String traceId,
    String profileName,
    RunMode runMode,
    Instant timestamp,
    String toolCallId,
    String toolName,
    SideEffectClass sideEffectClass,
    List<String> argumentKeys,
    Map<String, String> projectedArguments,
    String argumentPreview,
    boolean inputRedacted,
    Boolean toolSuccess,
    Long toolDurationMs,
    ToolExecutionMode toolExecutionMode,
    String resultSummary,
    Boolean resultTruncated,
    Boolean resultRedacted,
    RunStatus terminalStatus,
    String terminalReason,
    Boolean partialOutputIncomplete,
    Instant finishedAt,
    String errorSummary) {

  public HookContext {
    Objects.requireNonNull(eventId, "eventId 不能为空");
    Objects.requireNonNull(hookPoint, "hookPoint 不能为空");
    Objects.requireNonNull(sessionId, "sessionId 不能为空");
    Objects.requireNonNull(profileName, "profileName 不能为空");
    runMode = (runMode == null) ? RunMode.NORMAL : runMode;
    timestamp = (timestamp == null) ? Instant.now() : timestamp;
    argumentKeys = (argumentKeys == null) ? List.of() : List.copyOf(argumentKeys);
    projectedArguments = (projectedArguments == null) ? Map.of() : Map.copyOf(projectedArguments);
  }
}
