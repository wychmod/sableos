package com.sableos.channel.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.run.RunEvent;
import com.sableos.core.run.RunEventType;
import com.sableos.core.terminal.TerminalRenderMode;
import com.sableos.core.terminal.TerminalViewMode;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 045：CLI 对 {@code TOOL_OUTPUT} 的渲染——仅 DETAIL、按通道前缀、尾段补一行、PLAIN 零 ANSI。 */
class RunEventRendererToolOutputTest {

  @Test
  @DisplayName("DETAIL 按通道前缀逐行输出，stderr 与 stdout 分开")
  void detailRendersPerChannelLines() {
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    RunEventRenderer renderer = detailRenderer(buf);

    renderer.onEvent(output(1, "call-1", "stdout", "compile ok\n"));
    renderer.onEvent(output(2, "call-1", "stderr", "warning: slow\n"));

    String printed = buf.toString(StandardCharsets.UTF_8);
    assertThat(printed).contains("[stdout] compile ok").contains("[stderr] warning: slow");
    assertThat(printed).doesNotContain("\u001B");
  }

  @Test
  @DisplayName("COMPACT 视图完全不输出增量（既有输出零变化）")
  void compactIgnoresToolOutput() {
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    RunEventRenderer renderer =
        new RunEventRenderer(
            new PrintStream(buf, true, StandardCharsets.UTF_8), TerminalRenderMode.PLAIN);

    renderer.onEvent(output(1, "call-1", "stdout", "noise\n"));

    assertThat(buf.toString(StandardCharsets.UTF_8)).isEmpty();
  }

  @Test
  @DisplayName("无换行残段在 TOOL_FINISHED 到达时补一行，且只出现一次")
  void carryIsFlushedOnceOnToolFinished() {
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    RunEventRenderer renderer = detailRenderer(buf);

    renderer.onEvent(output(1, "call-1", "stdout", "tail-without-newline"));
    assertThat(buf.toString(StandardCharsets.UTF_8)).isEmpty();

    renderer.onEvent(toolFinished(2, "call-1"));
    renderer.onEvent(toolFinished(3, "call-1"));

    String printed = buf.toString(StandardCharsets.UTF_8);
    assertThat(countOf(printed, "tail-without-newline")).isEqualTo(1);
    assertThat(printed).contains("[stdout] tail-without-newline");
  }

  @Test
  @DisplayName("截断提示单独一行，与正文区分")
  void truncationNoticeIsRenderedDistinctly() {
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    RunEventRenderer renderer = detailRenderer(buf);

    renderer.onEvent(truncated(1, "call-1", "stdout"));

    assertThat(buf.toString(StandardCharsets.UTF_8)).contains("[stdout] 实时输出已达上限，后续不再显示");
  }

  @Test
  @DisplayName("运行终态前把残留段补出，避免异常路径丢文字")
  void terminalFlushesRemainingCarry() {
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    RunEventRenderer renderer = detailRenderer(buf);

    renderer.onEvent(output(1, "call-1", "stderr", "unterminated"));
    renderer.onEvent(terminal(2));

    assertThat(buf.toString(StandardCharsets.UTF_8)).contains("[stderr] unterminated");
  }

  private static RunEventRenderer detailRenderer(ByteArrayOutputStream buf) {
    RunEventRenderer renderer =
        new RunEventRenderer(
            new PrintStream(buf, true, StandardCharsets.UTF_8), TerminalRenderMode.PLAIN);
    renderer.switchView(TerminalViewMode.DETAIL);
    return renderer;
  }

  private static RunEvent output(long seq, String toolCallId, String stream, String text) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("toolCallId", toolCallId);
    payload.put("toolName", "shell");
    payload.put("stream", stream);
    payload.put("seq", seq);
    payload.put("text", text);
    payload.put("redacted", false);
    return event(seq, RunEventType.TOOL_OUTPUT, payload);
  }

  private static RunEvent truncated(long seq, String toolCallId, String stream) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("toolCallId", toolCallId);
    payload.put("toolName", "shell");
    payload.put("stream", stream);
    payload.put("seq", seq);
    payload.put("text", "（后续输出不再发布）");
    payload.put("redacted", false);
    payload.put("truncated", true);
    return event(seq, RunEventType.TOOL_OUTPUT, payload);
  }

  private static RunEvent toolFinished(long seq, String toolCallId) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("toolCallId", toolCallId);
    payload.put("toolName", "shell");
    payload.put("success", true);
    payload.put("durationMs", 12);
    payload.put("summary", "exitCode=0");
    return event(seq, RunEventType.TOOL_FINISHED, payload);
  }

  private static RunEvent terminal(long seq) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("status", "COMPLETED");
    payload.put("terminalReason", "COMPLETED");
    payload.put("errorMessage", null);
    payload.put("partialOutputIncomplete", false);
    return event(seq, RunEventType.RUN_TERMINAL, payload);
  }

  private static RunEvent event(long seq, RunEventType type, Map<String, Object> payload) {
    return new RunEvent(
        "e" + seq, "run-1", "session-1", "trace-1", seq, type, Instant.now(), payload);
  }

  private static int countOf(String text, String needle) {
    int count = 0;
    int from = 0;
    while (true) {
      int index = text.indexOf(needle, from);
      if (index < 0) {
        return count;
      }
      count++;
      from = index + needle.length();
    }
  }
}
