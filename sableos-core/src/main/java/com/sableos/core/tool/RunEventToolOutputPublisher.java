package com.sableos.core.tool;

import com.sableos.core.run.RunEventSink;
import com.sableos.core.run.RunEventType;
import com.sableos.core.security.SensitiveDataSanitizer;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 把工具增量输出适配成 018 {@code TOOL_OUTPUT} 运行事件（045）。
 *
 * <p><b>脱敏是这一层的职责</b>：工具侧按行 / 块切分后把原文交进来，这里统一走 {@link SensitiveDataSanitizer}，
 * 保证配置密钥与内置凭据模式只有一份规则。工具侧不做第二套脱敏，否则迟早与这里漂移。
 *
 * <p><b>发布是旁路</b>：任何异常都被吞掉并停用本通道——一条命令的输出推不出去，不该让命令本身失败。
 */
public final class RunEventToolOutputPublisher implements ToolOutputPublisher {

  private final RunEventSink sink;
  private final String toolCallId;
  private final String toolName;
  private final SensitiveDataSanitizer sanitizer;

  /** 首次发布失败后停用本实例：一条命令的输出推不出去，不该在每一行上重复撞同一个异常。 */
  private volatile boolean disabled;

  /**
   * @param sink 运行事件发布口；null 时本实例不发布任何内容
   * @param toolCallId 本次工具调用标识（与 {@code TOOL_STARTED} / {@code TOOL_FINISHED} 一致）
   * @param toolName 工具名
   * @param sanitizer 脱敏器；null 时按「无配置密钥」处理
   */
  public RunEventToolOutputPublisher(
      RunEventSink sink, String toolCallId, String toolName, SensitiveDataSanitizer sanitizer) {
    this.sink = sink;
    this.toolCallId = toolCallId;
    this.toolName = toolName;
    this.sanitizer =
        sanitizer == null ? new SensitiveDataSanitizer(java.util.List.of()) : sanitizer;
  }

  @Override
  public void publish(ToolOutputStream stream, long seq, String text, boolean truncated) {
    if (disabled || sink == null || stream == null || text == null || text.isEmpty()) {
      return;
    }
    SensitiveDataSanitizer.SanitizeResult sanitized = sanitizer.sanitize(text);
    if (sanitized.text().isEmpty()) {
      return;
    }
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("toolCallId", toolCallId);
    payload.put("toolName", toolName);
    payload.put("stream", stream.wireName());
    payload.put("seq", seq);
    payload.put("text", sanitized.text());
    payload.put("redacted", sanitized.redacted());
    if (truncated) {
      // 只在提示段出现；普通增量不带该键，保持负载形状稳定。
      payload.put("truncated", true);
    }
    try {
      sink.emit(RunEventType.TOOL_OUTPUT, payload);
    } catch (RuntimeException ignored) {
      // 发布是旁路：事件总线异常不得让工具调用失败；同一次调用后续不再重试。
      disabled = true;
    }
  }
}
