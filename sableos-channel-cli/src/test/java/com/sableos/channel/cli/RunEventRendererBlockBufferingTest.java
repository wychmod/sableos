package com.sableos.channel.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.run.RunEvent;
import com.sableos.core.run.RunEventType;
import com.sableos.core.terminal.TerminalRenderMode;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 053：`TEXT_DELTA` 按块缓冲——正文行立即输出，围栏/表格攒齐后一次输出，工具事件不吞缓冲。 */
class RunEventRendererBlockBufferingTest {

  private static final String ANSWER =
      """
      下面是示例。

      ```python
      # example
      result = 2 ** 3
      ```

      | 名称 | 值 |
      | --- | ---: |
      | a | 1 |
      | bb | 22 |
      """;

  @Test
  @DisplayName("按 6 段 TEXT_DELTA 切在围栏与表格分隔行中间：正文先出、每块只出一次、顺序正确")
  void splitDeltasKeepOrderAndEmitEachBlockOnce() {
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    RunEventRenderer renderer = plainRenderer(buf);

    renderer.onEvent(text(1, "下面是示例。\n\n```python\n# exam"));
    String afterFirst = buf.toString(StandardCharsets.UTF_8);
    // 首行正文立即可见；围栏已经打开，代码内容还没收口。
    assertThat(afterFirst).contains("下面是示例。").doesNotContain("# example");

    renderer.onEvent(text(2, "ple\nresult = 2 ** 3\n``"));
    renderer.onEvent(text(3, "`\n\n| 名称 | 值 |\n| ---"));
    renderer.onEvent(text(4, " | ---: |\n| a | 1 |\n| "));
    renderer.onEvent(text(5, "bb | 22 |\n\n完成。"));
    // 正文最后一段没有换行，由运行终态收尾（真实链路里 AgentService 发完正文后必有 RUN_TERMINAL）。
    renderer.onEvent(terminal(6));

    String printed = buf.toString(StandardCharsets.UTF_8);
    assertThat(countOf(printed, "# example")).isEqualTo(1);
    assertThat(countOf(printed, "result = 2 ** 3")).isEqualTo(1);
    assertThat(countOf(printed, "| 名称")).isEqualTo(1);
    assertThat(printed).doesNotContain("\u001B[");
    assertThat(printed).contains("完成。");

    int body = printed.indexOf("下面是示例。");
    int comment = printed.indexOf("# example");
    int power = printed.indexOf("result = 2 ** 3");
    int header = printed.indexOf("名称");
    int last = printed.indexOf("完成。");
    assertThat(body).isLessThan(comment);
    assertThat(comment).isLessThan(power);
    assertThat(power).isLessThan(header);
    assertThat(header).isLessThan(last);
  }

  @Test
  @DisplayName("围栏中间插入工具事件：未闭合围栏先按原文吐出，事件照常渲染")
  void toolEventFlushesOpenFenceBeforeRendering() {
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    RunEventRenderer renderer = plainRenderer(buf);

    renderer.onEvent(text(1, "```java\nint x = 1;\n"));
    renderer.onEvent(
        new RunEvent(
            "e2",
            "run-1",
            "session-1",
            "trace-1",
            2,
            RunEventType.TOOL_STARTED,
            Instant.now(),
            Map.of("toolName", "read_file")));

    String printed = buf.toString(StandardCharsets.UTF_8);
    int code = printed.indexOf("int x = 1;");
    int tool = printed.indexOf("[工具] read_file");
    assertThat(code).isGreaterThanOrEqualTo(0);
    assertThat(tool).isGreaterThan(code);
    assertThat(countOf(printed, "int x = 1;")).isEqualTo(1);
  }

  @Test
  @DisplayName("未闭合围栏在 RUN_TERMINAL 收尾时按原文输出，不丢字不重复")
  void unterminatedFenceIsFlushedOnTerminal() {
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    RunEventRenderer renderer = plainRenderer(buf);

    renderer.onEvent(text(1, "答案如下\n```text\n没闭合的一行"));
    renderer.onEvent(terminal(2));

    String printed = buf.toString(StandardCharsets.UTF_8);
    assertThat(countOf(printed, "没闭合的一行")).isEqualTo(1);
    assertThat(printed).contains("答案如下");
  }

  @Test
  @DisplayName("换 runId 时未闭合块按原文收尾，下一轮不混入上一轮内容")
  void newRunDoesNotInheritPreviousBlock() {
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    RunEventRenderer renderer = plainRenderer(buf);

    renderer.onEvent(textForRun(1, "run-1", "上一轮\n```\n上一轮的代码\n"));
    renderer.onEvent(textForRun(1, "run-2", "下一轮正文\n"));

    String printed = buf.toString(StandardCharsets.UTF_8);
    int old = printed.indexOf("上一轮的代码");
    int next = printed.indexOf("下一轮正文");
    assertThat(old).isGreaterThanOrEqualTo(0);
    assertThat(next).isGreaterThan(old);
    assertThat(countOf(printed, "上一轮的代码")).isEqualTo(1);
  }

  @Test
  @DisplayName("TTY 模式：代码块与表格带样式，剥掉 ANSI 后与 plain 逐字节相等")
  void ttyMatchesPlainAfterStrippingAnsi() {
    String plain = renderAll(TerminalRenderMode.PLAIN);
    String tty = renderAll(TerminalRenderMode.TTY_RICH);

    assertThat(tty).contains("\u001B[");
    assertThat(MarkdownBlockRendererTest.stripAnsi(tty)).isEqualTo(plain);
  }

  @Test
  @DisplayName("COMPACT 与 DETAIL 视图的正文块输出一致，刷视图不改变排版")
  void blockRenderingIsViewModeIndependent() {
    ByteArrayOutputStream compactBuf = new ByteArrayOutputStream();
    RunEventRenderer compact = plainRenderer(compactBuf);
    compact.onEvent(text(1, ANSWER));

    ByteArrayOutputStream detailBuf = new ByteArrayOutputStream();
    RunEventRenderer detail = plainRenderer(detailBuf);
    detail.switchView(com.sableos.core.terminal.TerminalViewMode.DETAIL);
    detail.onEvent(text(1, ANSWER));

    assertThat(detailBuf.toString(StandardCharsets.UTF_8))
        .isEqualTo(compactBuf.toString(StandardCharsets.UTF_8));
  }

  private static String renderAll(TerminalRenderMode mode) {
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    RunEventRenderer renderer = new RunEventRenderer(newPrintStream(buf), mode);
    renderer.onEvent(text(1, "正文\n"));
    renderer.onEvent(text(2, "```python\n# example\nresult = 2 ** 3\n```\n"));
    renderer.onEvent(text(3, "| 名称 | 值 |\n| --- | ---: |\n| 依赖 | 3 |\n"));
    return buf.toString(StandardCharsets.UTF_8);
  }

  private static RunEventRenderer plainRenderer(ByteArrayOutputStream buf) {
    return new RunEventRenderer(newPrintStream(buf), TerminalRenderMode.PLAIN);
  }

  private static PrintStream newPrintStream(ByteArrayOutputStream buf) {
    return new PrintStream(buf, true, StandardCharsets.UTF_8);
  }

  private static RunEvent text(long seq, String payload) {
    return textForRun(seq, "run-1", payload);
  }

  private static RunEvent textForRun(long seq, String runId, String payload) {
    return new RunEvent(
        "e" + seq,
        runId,
        "session-1",
        "trace-1",
        seq,
        RunEventType.TEXT_DELTA,
        Instant.now(),
        Map.of("text", payload));
  }

  private static RunEvent terminal(long seq) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("status", "COMPLETED");
    payload.put("terminalReason", "COMPLETED");
    payload.put("errorMessage", null);
    payload.put("partialOutputIncomplete", false);
    return new RunEvent(
        "e" + seq,
        "run-1",
        "session-1",
        "trace-1",
        seq,
        RunEventType.RUN_TERMINAL,
        Instant.now(),
        payload);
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
