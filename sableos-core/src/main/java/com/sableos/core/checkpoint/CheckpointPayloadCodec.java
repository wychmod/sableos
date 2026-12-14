package com.sableos.core.checkpoint;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;

/**
 * {@link CheckpointPayload} 与 {@code payload_json} 互转（057 FR-002）。
 *
 * <p>写入用扁平 JSON、读取对未知字段宽容：新增字段不会让旧行读不出来（前向兼容），字段缺失按默认值补齐；结构无法解析时返回 {@code
 * null}，由调用方按「不可恢复」处理，绝不猜测一份半成品载荷。
 */
public final class CheckpointPayloadCodec {

  private static final ObjectMapper MAPPER =
      new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

  private CheckpointPayloadCodec() {}

  /**
   * 序列化载荷。
   *
   * @param payload 载荷
   * @return JSON 文本
   * @throws IllegalStateException 序列化失败（理论上不会发生：载荷只含字符串 / 数值 / 列表）
   */
  public static String encode(CheckpointPayload payload) {
    try {
      return MAPPER.writeValueAsString(payload);
    } catch (JsonProcessingException failure) {
      throw new IllegalStateException("运行快照载荷序列化失败", failure);
    }
  }

  /**
   * 反序列化载荷。
   *
   * @param json JSON 文本；null / 空白 / 不可解析时返回 {@code null}
   * @return 载荷或 {@code null}
   */
  public static CheckpointPayload decode(String json) {
    if (json == null || json.isBlank()) {
      return null;
    }
    try {
      CheckpointPayload raw = MAPPER.readValue(json, CheckpointPayload.class);
      return normalize(raw);
    } catch (JsonProcessingException failure) {
      return null;
    }
  }

  /**
   * 从载荷里取「待核对项」的人类可读描述（供只读端点展示）。
   *
   * @param payload 载荷（可空）
   * @return 描述列表；无载荷时为空表
   */
  public static List<String> pendingVerificationItems(CheckpointPayload payload) {
    if (payload == null) {
      return List.of();
    }
    List<String> items = new ArrayList<>();
    for (ToolActionState action : payload.callsNeedingVerification()) {
      items.add("工具 " + safe(action.toolName()) + "（" + action.sideEffect() + "）的结果未确认，恢复前请核对");
    }
    if (payload.truncated()) {
      items.add("已确认结果超过上限，较早的结果摘要未保留在快照中");
    }
    if (payload.messagesTruncated()) {
      items.add("会话历史副本超过上限，较早的消息未保留在快照中");
    }
    return List.copyOf(items);
  }

  private static CheckpointPayload normalize(CheckpointPayload raw) {
    if (raw == null) {
      return null;
    }
    return new CheckpointPayload(
        raw.schemaVersion() <= 0 ? CheckpointPayload.CURRENT_SCHEMA_VERSION : raw.schemaVersion(),
        raw.originalTask(),
        Math.max(0, raw.messageCount()),
        raw.lastMessageIndex(),
        raw.messagesJson(),
        raw.messagesTruncated(),
        raw.todos(),
        raw.pendingToolCalls(),
        raw.confirmedResults(),
        raw.toolActions(),
        raw.remainingActiveBudgetMs(),
        raw.workspaceId(),
        raw.approvalBinding(),
        raw.truncated(),
        raw.configFingerprint(),
        raw.toolGrant());
  }

  private static String safe(String value) {
    return value == null ? "" : value.replaceAll("[\r\n]", "_");
  }
}
