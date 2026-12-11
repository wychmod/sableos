package com.sableos.core.tool;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.run.RunEvent;
import com.sableos.core.run.RunEventSink;
import com.sableos.core.run.RunEventType;
import com.sableos.core.security.SensitiveDataSanitizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 045：工具增量输出的发布口。脱敏、负载形状与「发布是旁路」三条各有用例。
 *
 * <p>脱敏必须在发布口做，工具侧不做——这里的用例直接对发布口喂原文，验证跨块凭据在整行到达后能被替换。
 */
class RunEventToolOutputPublisherTest {

  private static final String TOOL_CALL_ID = "call-1";

  @Test
  @DisplayName("发布 TOOL_OUTPUT：负载固定六键，stream 取小写，seq 原样透传")
  void publish_emitsFixedPayload() {
    List<RunEvent> events = new ArrayList<>();
    RunEventToolOutputPublisher publisher =
        new RunEventToolOutputPublisher(sink(events), TOOL_CALL_ID, "shell", sanitizer());

    publisher.publish(ToolOutputStream.STDOUT, 1L, "hello\n", false);

    assertThat(events).hasSize(1);
    RunEvent event = events.get(0);
    assertThat(event.type()).isEqualTo(RunEventType.TOOL_OUTPUT);
    assertThat(event.payload())
        .containsOnlyKeys("toolCallId", "toolName", "stream", "seq", "text", "redacted");
    assertThat(event.payload().get("toolCallId")).isEqualTo(TOOL_CALL_ID);
    assertThat(event.payload().get("toolName")).isEqualTo("shell");
    assertThat(event.payload().get("stream")).isEqualTo("stdout");
    assertThat(event.payload().get("seq")).isEqualTo(1L);
    assertThat(event.payload().get("text")).isEqualTo("hello\n");
    assertThat(event.payload().get("redacted")).isEqualTo(false);
  }

  @Test
  @DisplayName("stderr 通道写 stderr；空文本不发")
  void publish_stderrAndEmpty() {
    List<RunEvent> events = new ArrayList<>();
    RunEventToolOutputPublisher publisher =
        new RunEventToolOutputPublisher(sink(events), TOOL_CALL_ID, "shell", sanitizer());

    publisher.publish(ToolOutputStream.STDERR, 2L, "warn\n", false);
    publisher.publish(ToolOutputStream.STDERR, 3L, "", false);
    publisher.publish(ToolOutputStream.STDERR, 4L, null, false);

    assertThat(events).hasSize(1);
    assertThat(events.get(0).payload().get("stream")).isEqualTo("stderr");
  }

  @Test
  @DisplayName("一行内拼出的假凭据在发布前被替换为 [REDACTED]，redacted=true")
  void publish_redactsCredentialInSingleChunk() {
    List<RunEvent> events = new ArrayList<>();
    RunEventToolOutputPublisher publisher =
        new RunEventToolOutputPublisher(sink(events), TOOL_CALL_ID, "shell", sanitizer());

    // 工具侧已经按行缓冲：跨两次写入拼出的凭据在这一行里是完整的，逐块脱敏匹配不上、整行匹配得上。
    publisher.publish(ToolOutputStream.STDOUT, 1L, "token: sk-abcdefghijklmnop\n", false);

    String text = (String) events.get(0).payload().get("text");
    assertThat(text)
        .doesNotContain("sk-abcdefghijklmnop")
        .contains(SensitiveDataSanitizer.REDACTED);
    assertThat(events.get(0).payload().get("redacted")).isEqualTo(true);
  }

  @Test
  @DisplayName("配置密钥按字面量替换（不止内置模式）")
  void publish_redactsConfiguredSecret() {
    List<RunEvent> events = new ArrayList<>();
    SensitiveDataSanitizer withSecret = new SensitiveDataSanitizer(List.of("s3cr3t-value-42"));
    RunEventToolOutputPublisher publisher =
        new RunEventToolOutputPublisher(sink(events), TOOL_CALL_ID, "shell", withSecret);

    publisher.publish(ToolOutputStream.STDOUT, 1L, "patching s3cr3t-value-42 now\n", false);

    assertThat((String) events.get(0).payload().get("text")).doesNotContain("s3cr3t-value-42");
    assertThat(events.get(0).payload().get("redacted")).isEqualTo(true);
  }

  @Test
  @DisplayName("普通文本不被改写，redacted=false")
  void publish_keepsPlainTextAndFlagFalse() {
    List<RunEvent> events = new ArrayList<>();
    RunEventToolOutputPublisher publisher =
        new RunEventToolOutputPublisher(sink(events), TOOL_CALL_ID, "shell", sanitizer());

    publisher.publish(ToolOutputStream.STDOUT, 1L, "BUILD SUCCESSFUL in 12s\n", false);

    assertThat(events.get(0).payload().get("text")).isEqualTo("BUILD SUCCESSFUL in 12s\n");
    assertThat(events.get(0).payload().get("redacted")).isEqualTo(false);
  }

  @Test
  @DisplayName("截断提示段带 truncated=true；普通段不带该键")
  void publish_truncationFlagOnlyOnNotice() {
    List<RunEvent> events = new ArrayList<>();
    RunEventToolOutputPublisher publisher =
        new RunEventToolOutputPublisher(sink(events), TOOL_CALL_ID, "shell", sanitizer());

    publisher.publish(ToolOutputStream.STDOUT, 1L, "a\n", false);
    publisher.publish(ToolOutputStream.STDOUT, 2L, "（后续输出不再发布）", true);

    assertThat(events.get(0).payload()).doesNotContainKey("truncated");
    assertThat(events.get(1).payload().get("truncated")).isEqualTo(true);
  }

  @Test
  @DisplayName("没有 sink 时静默：不抛、不发")
  void publish_withoutSinkIsSilent() {
    RunEventToolOutputPublisher publisher =
        new RunEventToolOutputPublisher(null, TOOL_CALL_ID, "shell", sanitizer());

    publisher.publish(ToolOutputStream.STDOUT, 1L, "ignored\n", false);
    // 走到这里即证明没有抛异常；无可断言的输出是「零发布」本身。
  }

  @Test
  @DisplayName("发布口异常被吞掉，且之后不再重试同一 sink（旁路不得拖垮工具）")
  void publish_swallowsSinkFailureAndDisables() {
    List<RunEventType> attempts = new ArrayList<>();
    RunEventSink failing =
        (type, payload) -> {
          attempts.add(type);
          throw new IllegalStateException("bus down");
        };
    RunEventToolOutputPublisher publisher =
        new RunEventToolOutputPublisher(failing, TOOL_CALL_ID, "shell", sanitizer());

    publisher.publish(ToolOutputStream.STDOUT, 1L, "first\n", false);
    publisher.publish(ToolOutputStream.STDOUT, 2L, "second\n", false);

    assertThat(attempts).as("首次失败后停用，不在每一行上重复撞同一个异常").hasSize(1);
  }

  private static RunEventSink sink(List<RunEvent> target) {
    return (RunEventType type, Map<String, Object> payload) -> {
      target.add(
          new RunEvent(
              "evt-" + target.size(),
              "run-1",
              "session-1",
              "trace-1",
              target.size() + 1L,
              type,
              java.time.Instant.now(),
              payload));
      return null;
    };
  }

  private static SensitiveDataSanitizer sanitizer() {
    return new SensitiveDataSanitizer(List.of());
  }
}
