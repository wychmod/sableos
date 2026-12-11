package com.sableos.tool.builtin;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.tool.ToolOutputPublisher;
import com.sableos.core.tool.ToolOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 045：增量发布泵本身的切分 / 上限 / 尾段语义。纯内存，与 OS 无关。
 *
 * <p>脱敏不在这里测——泵只负责把凭据落在同一段里，替换由 core 的发布口做 （{@code
 * RunEventToolOutputPublisherTest}）。这里钉的是「一段一行」「超长行留 carry」「超限只发一次提示」 「尾段只发一次」。
 */
class StreamingOutputPumpTest {

  @Test
  @DisplayName("按换行切段：一次读入多行 → 每行一段，行尾换行保留")
  void accept_splitsOnNewlines() {
    RecordingPublisher publisher = new RecordingPublisher();
    StreamingOutputPump pump = pump(ToolOutputStream.STDOUT, publisher, 1024);

    pump.accept(bytes("one\ntwo\nthree"), 0, bytes("one\ntwo\nthree").length);
    pump.close();

    assertThat(publisher.texts()).containsExactly("one\n", "two\n", "three");
    assertThat(publisher.seqs()).containsExactly(1L, 2L, 3L);
  }

  @Test
  @DisplayName("跨两次读入的一行合成一段：凭据不会在块边界被切开")
  void accept_joinsLineAcrossReads() {
    RecordingPublisher publisher = new RecordingPublisher();
    StreamingOutputPump pump = pump(ToolOutputStream.STDOUT, publisher, 1024);

    String first = "token: sk-";
    String second = "abcdefghijklmnop\n";
    pump.accept(bytes(first), 0, first.length());
    assertThat(publisher.chunks()).as("没遇到换行前不发布").isEmpty();
    pump.accept(bytes(second), 0, second.length());

    assertThat(publisher.texts()).containsExactly("token: sk-abcdefghijklmnop\n");
  }

  @Test
  @DisplayName("无换行尾段在 close 时发布一次；重复 close 不重复发布")
  void close_emitsTailExactlyOnce() {
    RecordingPublisher publisher = new RecordingPublisher();
    StreamingOutputPump pump = pump(ToolOutputStream.STDOUT, publisher, 1024);

    String tail = "tests: 12 passed, 0 failed";
    pump.accept(bytes(tail), 0, tail.length());
    assertThat(publisher.chunks()).isEmpty();

    pump.close();
    pump.close();

    assertThat(publisher.texts()).containsExactly(tail);
    assertThat(publisher.seqs()).containsExactly(1L);
  }

  @Test
  @DisplayName("超长行留 carry：只发布已缓冲 - 256 字节，尾部留到下一次")
  void accept_keepsCarryForLongLine() {
    RecordingPublisher publisher = new RecordingPublisher();
    int limit = 100;
    StreamingOutputPump pump = pump(ToolOutputStream.STDOUT, publisher, limit);

    String line = "x".repeat(limit + StreamingOutputPump.CARRY + 50);
    pump.accept(bytes(line), 0, line.length());

    // 缓冲刚超过「上限 + carry」：先发一块 4096 字节（不超过剩余预算），尾部 carry 留在缓冲里。
    assertThat(publisher.chunks()).hasSize(1);
    assertThat(publisher.chunks().get(0))
        .hasSize(Math.min(StreamingOutputPump.LONG_LINE_BLOCK, limit));

    pump.close();
    // 剩下的部分装不进预算（上限已用掉一大半），补一条截断提示。
    assertThat(publisher.chunks()).last().isEqualTo(StreamingOutputPump.TRUNCATION_NOTICE);
    assertThat(pump.publishedBytes())
        .isLessThanOrEqualTo(
            limit + StreamingOutputPump.TRUNCATION_NOTICE.getBytes(StandardCharsets.UTF_8).length);
  }

  @Test
  @DisplayName("发布超上限：只发一条 truncated 提示，之后不再发布（但仍不抛）")
  void accept_emitsSingleTruncationNotice() {
    RecordingPublisher publisher = new RecordingPublisher();
    int limit = 32;
    StreamingOutputPump pump = pump(ToolOutputStream.STDOUT, publisher, limit);

    pump.accept(bytes("aaaaaaaaaaaaaaaa\n"), 0, 17);
    pump.accept(bytes("bbbbbbbbbbbbbbbb\n"), 0, 17);
    pump.accept(bytes("cccccccccccccccc\n"), 0, 17);
    pump.close();

    // 第一行 17 字节 ≤ 32：正常发布；第二行会越过上限，改发一条提示；第三行被丢弃。
    assertThat(publisher.chunks()).hasSize(2);
    assertThat(publisher.chunks().get(0)).isEqualTo("aaaaaaaaaaaaaaaa\n");
    assertThat(publisher.chunks().get(1)).isEqualTo(StreamingOutputPump.TRUNCATION_NOTICE);
    assertThat(publisher.truncated()).containsExactly(false, true);
    assertThat(pump.limitReached()).isTrue();
  }

  @Test
  @DisplayName("超限提示只发一次：后续行既不发布也不再触发提示")
  void accept_truncationNoticeIsOnce() {
    RecordingPublisher publisher = new RecordingPublisher();
    StreamingOutputPump pump = pump(ToolOutputStream.STDOUT, publisher, 16);

    for (int i = 0; i < 10; i++) {
      pump.accept(bytes("0123456789abcdef\n"), 0, 17);
    }
    pump.close();

    assertThat(publisher.chunks()).hasSize(1);
    assertThat(publisher.chunks().get(0)).isEqualTo(StreamingOutputPump.TRUNCATION_NOTICE);
  }

  @Test
  @DisplayName("发布量有界：单通道总字节不超过上限 + 提示段")
  void accept_publishedBytesStayBounded() {
    RecordingPublisher publisher = new RecordingPublisher();
    int limit = 64;
    StreamingOutputPump pump = pump(ToolOutputStream.STDOUT, publisher, limit);

    for (int i = 0; i < 100; i++) {
      String line = "line-" + i + "\n";
      pump.accept(bytes(line), 0, line.length());
    }
    pump.close();

    long noticeBytes =
        StreamingOutputPump.TRUNCATION_NOTICE.getBytes(StandardCharsets.UTF_8).length;
    assertThat(pump.publishedBytes()).isLessThanOrEqualTo(limit + noticeBytes);
  }

  @Test
  @DisplayName("两路通道各自独立计数与序号")
  void twoChannelsAreIndependent() {
    RecordingPublisher out = new RecordingPublisher();
    RecordingPublisher err = new RecordingPublisher();
    StreamingOutputPump outPump = pump(ToolOutputStream.STDOUT, out, 1024);
    StreamingOutputPump errPump = pump(ToolOutputStream.STDERR, err, 1024);

    outPump.accept(bytes("o1\n"), 0, 3);
    errPump.accept(bytes("e1\n"), 0, 3);
    outPump.accept(bytes("o2\n"), 0, 3);
    outPump.close();
    errPump.close();

    assertThat(out.texts()).containsExactly("o1\n", "o2\n");
    assertThat(err.texts()).containsExactly("e1\n");
    assertThat(out.streams()).containsOnly(ToolOutputStream.STDOUT);
    assertThat(err.streams()).containsOnly(ToolOutputStream.STDERR);
  }

  /** 记录发布内容的测试替身。 */
  private static final class RecordingPublisher implements ToolOutputPublisher {

    private final List<String> chunks = new ArrayList<>();
    private final List<Long> seqs = new ArrayList<>();
    private final List<Boolean> truncated = new ArrayList<>();
    private final List<ToolOutputStream> streams = new ArrayList<>();

    @Override
    public void publish(ToolOutputStream stream, long seq, String text, boolean isTruncated) {
      streams.add(stream);
      seqs.add(seq);
      chunks.add(text);
      truncated.add(isTruncated);
    }

    List<String> chunks() {
      return chunks;
    }

    List<String> texts() {
      return chunks;
    }

    List<Long> seqs() {
      return seqs;
    }

    List<Boolean> truncated() {
      return truncated;
    }

    List<ToolOutputStream> streams() {
      return streams;
    }
  }

  private static StreamingOutputPump pump(
      ToolOutputStream stream, ToolOutputPublisher publisher, int limit) {
    return new StreamingOutputPump(stream, publisher, StandardCharsets.UTF_8, limit);
  }

  private static byte[] bytes(String value) {
    return value.getBytes(StandardCharsets.UTF_8);
  }
}
