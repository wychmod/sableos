package com.sableos.core.checkpoint;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.session.MessageRole;
import com.sableos.core.session.SessionMessage;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 057：历史尾部副本的脱敏、整组截断与按位置合并。 */
class SessionHistoryCodecTest {

  private static final SensitiveDataSanitizer SANITIZER = new SensitiveDataSanitizer(List.of());

  @Test
  @DisplayName("尾部副本落库前脱敏：用户消息与工具参数里的密钥都被替换")
  void encodeTailRedactsSecrets() {
    List<SessionMessage> messages =
        List.of(
            SessionMessage.user("请用 api_key=sk-live-abcdefghijklmn 登录"),
            new SessionMessage(
                MessageRole.ASSISTANT,
                null,
                List.of(
                    new com.sableos.core.provider.ToolCallRequest(
                        "call-1", "login", "{\"token\":\"sk-live-abcdefghijklmn\"}")),
                null,
                null,
                null));

    SessionHistoryCodec.Encoded encoded =
        SessionHistoryCodec.encodeTail(messages, 65536, SANITIZER);

    assertThat(encoded.json()).doesNotContain("sk-live-abcdefghijklmn");
    assertThat(encoded.json()).contains(SensitiveDataSanitizer.REDACTED);
    // 配对标识不能被脱敏改掉，否则恢复后工具结果无法归位。
    assertThat(encoded.json()).contains("call-1");
  }

  @Test
  @DisplayName("超限时从尾部整组装入，不截出半个工具配对")
  void encodeTailKeepsToolGroupsWhole() {
    SessionMessage assistantWithCall =
        new SessionMessage(
            MessageRole.ASSISTANT,
            "x".repeat(400),
            List.of(
                new com.sableos.core.provider.ToolCallRequest(
                    "call-1", "read_file", "{\"path\":\"/a\"}")),
            null,
            null,
            null);
    List<SessionMessage> messages =
        List.of(
            SessionMessage.user("u".repeat(400)),
            assistantWithCall,
            new SessionMessage(
                MessageRole.TOOL, "r".repeat(400), List.of(), "read_file", true, "call-1"),
            SessionMessage.user("最后一句"));

    SessionHistoryCodec.Encoded encoded = SessionHistoryCodec.encodeTail(messages, 700, SANITIZER);

    assertThat(encoded.truncated()).isTrue();
    List<SessionMessage> decoded = SessionHistoryCodec.decode(encoded.json());
    assertThat(decoded).isNotEmpty();
    // 只要出现 TOOL，就必须有配对的前一条 ASSISTANT 携同 toolCallId。
    for (int i = 0; i < decoded.size(); i++) {
      SessionMessage message = decoded.get(i);
      if (message.role() != MessageRole.TOOL) {
        continue;
      }
      assertThat(i).isGreaterThan(0);
      assertThat(decoded.get(i - 1).toolCalls())
          .anyMatch(call -> call.id().equals(message.toolCallId()));
    }
  }

  @Test
  @DisplayName("存储侧已覆盖快照时刻时，尾部副本一个字节都不追加")
  void mergeSkipsWhenStoredAlreadyCoversSnapshot() {
    List<SessionMessage> tail = List.of(SessionMessage.user("[REDACTED]"));
    List<SessionMessage> stored = List.of(SessionMessage.user("原文"), SessionMessage.user("原文2"));

    List<SessionMessage> merged = SessionHistoryCodec.merge(stored, tail, 2);

    assertThat(merged).isEqualTo(stored);
  }

  @Test
  @DisplayName("存储侧缺失的那一段（未落库的工具结果）由尾部补齐")
  void mergeAppendsOnlyMissingSegment() {
    SessionMessage delayToolResult =
        new SessionMessage(MessageRole.TOOL, "已写入 /tmp/a", List.of(), "write_file", true, "c1");
    List<SessionMessage> stored = List.of(SessionMessage.user("改文件"));
    List<SessionMessage> tail =
        List.of(
            SessionMessage.user("改文件"),
            new SessionMessage(
                MessageRole.ASSISTANT,
                null,
                List.of(
                    new com.sableos.core.provider.ToolCallRequest(
                        "c1", "write_file", "{\"path\":\"/tmp/a\"}")),
                null,
                null,
                null),
            delayToolResult);

    List<SessionMessage> merged = SessionHistoryCodec.merge(stored, tail, 3);

    assertThat(merged).hasSize(3);
    assertThat(merged.get(0)).isEqualTo(stored.get(0));
    assertThat(merged.get(2).toolCallId()).isEqualTo("c1");
    assertThat(merged.get(2).content()).isEqualTo("已写入 /tmp/a");
  }

  @Test
  @DisplayName("存储历史为空时整体采用尾部（本轮从未落库）")
  void mergeUsesTailWhenStoreIsEmpty() {
    List<SessionMessage> tail = List.of(SessionMessage.user("任务"), SessionMessage.user("补充"));

    assertThat(SessionHistoryCodec.merge(List.of(), tail, 2)).containsExactlyElementsOf(tail);
  }

  @Test
  @DisplayName("不可解析的载荷解码为空表，不抛异常")
  void decodeToleratesGarbage() {
    assertThat(SessionHistoryCodec.decode("not-json")).isEmpty();
    assertThat(SessionHistoryCodec.decode(null)).isEmpty();
    assertThat(SessionHistoryCodec.decode("  ")).isEmpty();
  }
}
