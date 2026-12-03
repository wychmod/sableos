package com.sableos.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.session.MessageRole;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionMessage;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 020 TC-020-02：旧版无 toolCallId 的 sessions.messages_json 零迁移反序列化。 */
class LegacySessionDeserializationTest {

  private static final String LEGACY_JSON =
      "[{\"role\":\"USER\",\"content\":\"查天气并记录\",\"toolCalls\":[],\"toolName\":null,"
          + "\"success\":null},"
          + "{\"role\":\"ASSISTANT\",\"content\":\"\",\"toolCalls\":[{\"id\":\"call_1\","
          + "\"name\":\"get_weather\",\"argumentsJson\":\"{\\\"city\\\":\\\"Beijing\\\"}\"}],"
          + "\"toolName\":null,\"success\":null},"
          + "{\"role\":\"TOOL\",\"content\":\"晴 22C\",\"toolCalls\":[],"
          + "\"toolName\":\"get_weather\",\"success\":true}]";

  @Test
  @DisplayName("旧 JSON 反序列化成功，TOOL 条目 toolCallId 为 null")
  void legacyJsonDeserializesWithNullToolCallId() {
    Session session =
        JpaSessionManager.parseMessagesForTest(LEGACY_JSON, "s-legacy", "agent", "web");

    List<SessionMessage> messages = session.messages();
    assertThat(messages).hasSize(3);
    assertThat(messages.get(0).role()).isEqualTo(MessageRole.USER);
    assertThat(messages.get(0).content()).isEqualTo("查天气并记录");
    assertThat(messages.get(1).toolCalls()).hasSize(1);
    assertThat(messages.get(1).toolCalls().get(0).id()).isEqualTo("call_1");
    assertThat(messages.get(2).role()).isEqualTo(MessageRole.TOOL);
    assertThat(messages.get(2).toolCallId()).isNull();
    assertThat(messages.get(2).toolName()).isEqualTo("get_weather");
  }

  @Test
  @DisplayName("新 JSON 带 toolCallId 精确回读")
  void newJsonKeepsToolCallId() {
    String json =
        "[{\"role\":\"TOOL\",\"content\":\"ok\",\"toolCalls\":[],\"toolName\":\"web_fetch\","
            + "\"success\":true,\"toolCallId\":\"call_a1\"}]";
    Session session = JpaSessionManager.parseMessagesForTest(json, "s-new", "agent", "web");
    assertThat(session.messages().get(0).toolCallId()).isEqualTo("call_a1");
  }

  @SuppressWarnings("unused")
  private static Instant unused() {
    return Instant.now();
  }
}
