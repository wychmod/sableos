package com.sableos.core.prompt;

import com.sableos.core.session.MessageRole;
import com.sableos.core.session.SessionMessage;
import java.util.ArrayList;
import java.util.List;

/**
 * 包级不可分割历史单元（research D-03）。
 *
 * <p>当前 {@code PromptBuilder} 按单条消息切片，会把 {@code ASSISTANT(toolCalls=[A, B])} 与其后对应的 {@code
 * TOOL(A)}、 {@code TOOL(B)} 拆散，模型就会收到「有调用没结果」或「有结果没调用」的残缺历史。本类型把这类配对收成一个原子单元，整组保留或整组裁剪。
 *
 * <ul>
 *   <li>{@link Kind#SINGLE}：单条 {@code USER} / 无工具调用的 {@code ASSISTANT} / 无法配对的孤立历史条目（兼容旧脏数据，不崩溃）。
 *   <li>{@link Kind#TOOL_PAIR_GROUP}：一条带工具调用的 {@code ASSISTANT} 及其紧随其后的连续 {@code TOOL} 消息。
 * </ul>
 *
 * @param startIndex 该单元在完整消息列表中的起始下标（含）
 * @param endIndex 该单元的结束下标（不含）
 * @param kind 单元种类
 * @param messages 单元内的消息（按原顺序）
 */
public record HistoryUnit(int startIndex, int endIndex, Kind kind, List<SessionMessage> messages) {

  /** 单元种类。 */
  public enum Kind {
    SINGLE,
    TOOL_PAIR_GROUP
  }

  public HistoryUnit {
    messages = messages == null ? List.of() : List.copyOf(messages);
  }

  /** 单元内是否包含用户消息。 */
  public boolean containsUser() {
    return messages.stream().anyMatch(message -> message.role() == MessageRole.USER);
  }

  /** 把完整消息列表切成不可分割的历史单元。 */
  public static List<HistoryUnit> slice(List<SessionMessage> messages) {
    if (messages == null || messages.isEmpty()) {
      return List.of();
    }
    List<HistoryUnit> units = new ArrayList<>();
    int index = 0;
    while (index < messages.size()) {
      SessionMessage current = messages.get(index);
      if (current.role() == MessageRole.ASSISTANT && !current.toolCalls().isEmpty()) {
        int end = index + 1;
        int expected = current.toolCalls().size();
        int taken = 0;
        while (end < messages.size()
            && taken < expected
            && messages.get(end).role() == MessageRole.TOOL) {
          end++;
          taken++;
        }
        units.add(
            new HistoryUnit(
                index, end, Kind.TOOL_PAIR_GROUP, List.copyOf(messages.subList(index, end))));
        index = end;
        continue;
      }
      units.add(new HistoryUnit(index, index + 1, Kind.SINGLE, List.of(current)));
      index++;
    }
    return List.copyOf(units);
  }

  /**
   * 计算 {@code [0, index)} 这段前缀消息的 SHA-256 指纹（覆盖摘要用）。
   *
   * <p>逐条拼接角色、工具名与正文后取指纹；不依赖 JSON 序列化细节，重启后同一历史恒得同一指纹。
   *
   * @param messages 完整消息列表
   * @param index 半开上界
   * @return 64 位小写十六进制指纹
   */
  public static String digest(List<SessionMessage> messages, int index) {
    java.security.MessageDigest digest;
    try {
      digest = java.security.MessageDigest.getInstance("SHA-256");
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 不可用", e);
    }
    int limit = Math.max(0, Math.min(index, messages == null ? 0 : messages.size()));
    for (int i = 0; i < limit; i++) {
      SessionMessage message = messages.get(i);
      fed(digest, message.role().name());
      fed(digest, message.toolName());
      fed(digest, message.content());
      for (var call : message.toolCalls()) {
        fed(digest, call.id());
        fed(digest, call.name());
        fed(digest, call.argumentsJson());
      }
    }
    byte[] hash = digest.digest();
    StringBuilder hex = new StringBuilder(hash.length * 2);
    for (byte value : hash) {
      hex.append(Character.forDigit((value >> 4) & 0xF, 16));
      hex.append(Character.forDigit(value & 0xF, 16));
    }
    return hex.toString();
  }

  private static void fed(java.security.MessageDigest digest, String value) {
    digest.update((byte) 0x1F);
    if (value != null) {
      digest.update(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
  }
}
