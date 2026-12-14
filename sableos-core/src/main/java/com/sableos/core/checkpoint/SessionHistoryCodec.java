package com.sableos.core.checkpoint;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.session.SessionMessage;
import java.util.ArrayList;
import java.util.List;

/**
 * 会话历史尾部副本的编解码（057）。
 *
 * <p>复用 {@code SessionMessage} 的既有 JSON 形状（与 {@code sessions.messages_json} 同一序列化口径），因此恢复时直接把尾部接到
 * 存储里的历史后面即可，不需要第二套消息模型。
 *
 * <p><b>截断按整组进行</b>：019 的硬约定是 {@code ASSISTANT(toolCalls)} 与其 {@code TOOL} 结果必须整组配对。尾部副本从后往前整组装入，
 * 只允许在最前面留下「完整的组起点」，绝不截出半组配对——否则恢复后 {@code PromptBuilder} 会把整组降级为兼容文本，模型看到的历史 与实际执行不符。
 */
public final class SessionHistoryCodec {

  private static final ObjectMapper MAPPER =
      new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

  private SessionHistoryCodec() {}

  /**
   * 编码会话历史的尾部。
   *
   * @param messages 全量历史
   * @param maxBytes 字节上限
   * @param sanitizer 脱敏器；null 表示不脱敏（仅供不需要落库的调用方）
   * @return 尾部副本 JSON 与「是否截断」
   */
  public static Encoded encodeTail(
      List<SessionMessage> messages,
      int maxBytes,
      com.sableos.core.security.SensitiveDataSanitizer sanitizer) {
    List<SessionMessage> safe = sanitizer == null ? messages : sanitize(messages, sanitizer);
    return encodeTail(safe, maxBytes);
  }

  /**
   * 编码会话历史的尾部（不脱敏）。
   *
   * <p><b>落库的前缀必须走带脱敏器的重载</b>：这条路径只服务于「内存里比对、不需要持久化」的调用方。快照载荷一旦落库，就属于 FR-004
   * 的「任何凭据类字段一律不落」，绝不能把会话原文原样抄一份进去。
   *
   * @param messages 全量历史
   * @param maxBytes 字节上限
   * @return 尾部副本 JSON 与「是否截断」
   */
  public static Encoded encodeTail(List<SessionMessage> messages, int maxBytes) {
    if (messages == null || messages.isEmpty()) {
      return new Encoded(MAPPER.getNodeFactory().arrayNode().toString(), false);
    }
    String full = write(messages);
    if (full.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= maxBytes) {
      return new Encoded(full, false);
    }
    // 从后往前整组累加：ASSISTANT(toolCalls) 与紧随其后的 TOOL 结果属于同一组。
    List<List<SessionMessage>> groups = groups(messages);
    List<SessionMessage> tail = new ArrayList<>();
    int budget = maxBytes;
    for (int i = groups.size() - 1; i >= 0; i--) {
      List<SessionMessage> group = groups.get(i);
      String groupJson = write(group);
      int bytes = groupJson.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
      if (bytes + 2 > budget && !tail.isEmpty()) {
        break;
      }
      tail.addAll(0, group);
      budget -= bytes;
      if (budget <= 0) {
        break;
      }
    }
    if (tail.isEmpty()) {
      // 最后一组本身就超限：保留它（保正确性优先于体积），并明确标记截断。
      tail = groups.isEmpty() ? new ArrayList<>() : new ArrayList<>(groups.get(groups.size() - 1));
    }
    return new Encoded(write(tail), true);
  }

  /**
   * 解码历史尾部。
   *
   * @param json 尾部 JSON；null / 空白 / 不可解析时返回空表
   * @return 消息列表（不可变）
   */
  public static List<SessionMessage> decode(String json) {
    if (json == null || json.isBlank()) {
      return List.of();
    }
    try {
      List<SessionMessage> parsed =
          MAPPER.readValue(json, new TypeReference<List<SessionMessage>>() {});
      return parsed == null ? List.of() : List.copyOf(parsed);
    } catch (JsonProcessingException failure) {
      return List.of();
    }
  }

  /**
   * 把尾部副本并入存储侧历史。
   *
   * <p><b>按位置对齐，不按内容比对</b>：快照里的尾部是脱敏后的副本，存储侧是原文，内容比对必然对不上。但尾部在整段历史里的起点是确定的—— 快照当时的消息数（{@link
   * com.sableos.core.checkpoint.CheckpointPayload#messageCount()}）减去尾部条数。
   *
   * <p>于是规则很干净：
   *
   * <ul>
   *   <li>存储侧已经覆盖到快照时刻（{@code stored.size() >= messageCount}）：存储侧更权威，全部采用它，一个字节都不追加；
   *   <li>否则只追加存储侧缺失的那一段——正是「进程消失时还没来得及落库」的那几条（例如已回填但未保存的工具结果）。
   * </ul>
   *
   * <p>这样既不会把脱敏副本盖到原文上，也不会重复追加已经落库的历史。
   *
   * @param stored 存储侧当前历史
   * @param tail 快照里的历史尾部（已脱敏）
   * @param messageCount 快照时刻的会话消息总数
   * @return 合并后历史
   */
  public static List<SessionMessage> merge(
      List<SessionMessage> stored, List<SessionMessage> tail, int messageCount) {
    List<SessionMessage> base = stored == null ? List.of() : stored;
    if (tail == null || tail.isEmpty()) {
      return base;
    }
    if (messageCount > 0 && base.size() >= messageCount) {
      // 存储侧已经完整覆盖快照时刻，尾部是冗余副本。
      return base;
    }
    int tailStart = Math.max(0, messageCount - tail.size());
    int skip = Math.max(0, base.size() - tailStart);
    if (skip >= tail.size()) {
      return base;
    }
    List<SessionMessage> merged = new ArrayList<>(base);
    merged.addAll(tail.subList(skip, tail.size()));
    return List.copyOf(merged);
  }

  /** 逐条脱敏：文本与工具参数都会过脱敏器，工具名 / 角色 / 配对标识原样保留（配对不能断）。 */
  private static List<SessionMessage> sanitize(
      List<SessionMessage> messages, com.sableos.core.security.SensitiveDataSanitizer sanitizer) {
    if (messages == null) {
      return List.of();
    }
    List<SessionMessage> safe = new ArrayList<>(messages.size());
    for (SessionMessage message : messages) {
      if (message == null) {
        safe.add(null);
        continue;
      }
      List<com.sableos.core.provider.ToolCallRequest> calls = new ArrayList<>();
      for (com.sableos.core.provider.ToolCallRequest call : message.toolCalls()) {
        if (call == null) {
          continue;
        }
        calls.add(
            new com.sableos.core.provider.ToolCallRequest(
                call.id(), call.name(), sanitizer.sanitize(call.argumentsJson()).text()));
      }
      safe.add(
          new SessionMessage(
              message.role(),
              sanitizer.sanitize(message.content()).text(),
              calls,
              message.toolName(),
              message.success(),
              message.toolCallId()));
    }
    return List.copyOf(safe);
  }

  private static List<List<SessionMessage>> groups(List<SessionMessage> messages) {
    List<List<SessionMessage>> groups = new ArrayList<>();
    List<SessionMessage> current = null;
    for (SessionMessage message : messages) {
      if (message != null && message.role() == com.sableos.core.session.MessageRole.TOOL) {
        if (current == null) {
          current = new ArrayList<>();
          groups.add(current);
        }
        current.add(message);
        continue;
      }
      current = new ArrayList<>();
      current.add(message);
      groups.add(current);
    }
    return groups;
  }

  private static String write(List<SessionMessage> messages) {
    try {
      return MAPPER.writeValueAsString(messages);
    } catch (JsonProcessingException failure) {
      throw new IllegalStateException("会话历史尾部序列化失败", failure);
    }
  }

  /**
   * 编码结果。
   *
   * @param json 尾部 JSON
   * @param truncated 是否发生截断
   */
  public record Encoded(String json, boolean truncated) {}
}
