package com.sableos.channel.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 053：正文 / 围栏代码块 / 表格三种块的排版，以及可见宽度计算。 */
class MarkdownBlockRendererTest {

  private static final String PYTHON =
      """
      ```python
      # example
      def power():

          result = 2 ** 3
          return result
      ```
      """;

  @Test
  @DisplayName("围栏代码块在 plain 下逐字节保留注释、乘方、缩进与空行")
  void codeBlockPlainKeepsSourceVerbatim() {
    MarkdownBlockRenderer renderer = new MarkdownBlockRenderer(false);

    List<String> printed = render(PYTHON);

    assertThat(printed)
        .containsExactly(
            "# example", "def power():", "", "    result = 2 ** 3", "    return result");
    assertThat(String.join("\n", printed)).doesNotContain("\u001B[");
  }

  @Test
  @DisplayName("围栏代码块在 TTY 下只加统一颜色，剥掉颜色后与 plain 逐字节相等")
  void codeBlockTtyEqualsPlainAfterStrippingAnsi() {
    List<String> plain = render(PYTHON);
    List<String> tty = renderWithTty(PYTHON);

    assertThat(tty).hasSameSizeAs(plain);
    for (int index = 0; index < plain.size(); index++) {
      assertThat(stripAnsi(tty.get(index))).isEqualTo(plain.get(index));
    }
    assertThat(tty).allSatisfy(line -> assertThat(line).startsWith("\u001B[36m"));
  }

  @Test
  @DisplayName("波浪号围栏与更长的围栏都能识别，块内含反引号也不提前闭合")
  void tildeFenceAndLongerFenceAreRecognized() {
    List<String> tilde = render("~~~\ncode `x` here\n~~~\n");
    assertThat(tilde).containsExactly("code `x` here");

    List<String> longer = render("````\na\n```\nb\n````\n");
    assertThat(longer).containsExactly("a", "```", "b");
  }

  @Test
  @DisplayName("未闭合的围栏在 flush 时按原文输出，不丢字")
  void unterminatedFenceFlushesVerbatim() {
    MarkdownBlockRenderer renderer = new MarkdownBlockRenderer(false);
    List<String> printed = new ArrayList<>();
    printed.addAll(renderer.acceptLine("正文"));
    printed.addAll(renderer.acceptLine("```java"));
    printed.addAll(renderer.acceptLine("int x = 1;"));
    assertThat(renderer.inBlock()).isTrue();
    printed.addAll(renderer.flush());

    assertThat(printed).containsExactly("正文", "int x = 1;");
    assertThat(renderer.inBlock()).isFalse();
    assertThat(renderer.flush()).isEmpty();
  }

  @Test
  @DisplayName("表格按列对齐：中文按 2 列计、分隔行保留对齐标记、每行可见宽度一致")
  void tableAlignsColumnsCountingWideCharacters() {
    String table =
        """
        | 名称 | 说明 |
        | --- | ---: |
        | 依赖 | 3 |
        | spring | 12 |
        """;

    List<String> printed = render(table);

    assertThat(printed).hasSize(4);
    assertThat(printed.get(0)).contains("名称").contains("说明");
    assertThat(printed.get(1)).matches("\\|\\s*-{2,}\\s*\\|\\s*-{2,}:\\s*\\|");
    assertThat(printed.get(3)).contains("spring").contains("12");
    // 所有行（含中文行）的显示宽度必须一致，否则终端里会参差。
    int width = TerminalDisplayWidth.width(printed.get(0));
    assertThat(printed)
        .allSatisfy(line -> assertThat(TerminalDisplayWidth.width(line)).isEqualTo(width));
    // 右对齐列：数据紧贴右边框。
    assertThat(printed.get(2)).endsWith("3 |");
    assertThat(printed.get(3)).endsWith("12 |");
  }

  @Test
  @DisplayName("plain 表格零 ANSI；TTY 表头加粗但不破坏对齐")
  void tableTtyBoldsHeaderWithoutBreakingAlignment() {
    String table = """
        | name | value |
        | --- | --- |
        | a | 1 |
        """;

    List<String> plain = render(table);
    List<String> tty = renderWithTty(table);

    assertThat(String.join("\n", plain)).doesNotContain("\u001B[");
    assertThat(tty.get(0)).contains("\u001B[1m").contains("\u001B[0m");
    for (int index = 0; index < plain.size(); index++) {
      assertThat(stripAnsi(tty.get(index))).isEqualTo(plain.get(index));
    }
  }

  @Test
  @DisplayName("表格后接正文：表格在正文行到来时一次排版输出，顺序不变")
  void tableFlushesBeforeFollowingTextLine() {
    MarkdownBlockRenderer renderer = new MarkdownBlockRenderer(false);
    List<String> printed = new ArrayList<>();
    printed.addAll(renderer.acceptLine("| h1 | h2 |"));
    printed.addAll(renderer.acceptLine("| --- | --- |"));
    printed.addAll(renderer.acceptLine("| a | b |"));
    assertThat(printed).isEmpty();
    printed.addAll(renderer.acceptLine("后续正文"));

    assertThat(printed).hasSize(4);
    assertThat(printed.get(0)).contains("h1");
    assertThat(printed.get(1)).contains("---");
    assertThat(printed.get(2)).startsWith("| a").endsWith("|");
    assertThat(printed.get(3)).isEqualTo("后续正文");
  }

  @Test
  @DisplayName("只有表头没有分隔行时不伪造表格，原样输出")
  void singlePipeLineIsNotATable() {
    MarkdownBlockRenderer renderer = new MarkdownBlockRenderer(false);
    List<String> printed = new ArrayList<>();
    printed.addAll(renderer.acceptLine("| 这不是表格"));
    printed.addAll(renderer.flush());

    assertThat(printed).containsExactly("| 这不是表格");
  }

  @Test
  @DisplayName("转义竖线不切列，单元格内的竖线原样保留")
  void escapedPipeDoesNotSplitCells() {
    List<String> printed =
        render(
            """
            | op | mean |
            | --- | --- |
            | a \\| b | or |
            """);

    assertThat(printed.get(2)).contains("a | b").contains("or");
  }

  @Test
  @DisplayName("前导 4 个空格的反引号行不是围栏：按正文渲染，而不是整行消失")
  void indentedFenceLikeLineIsTextNotFence() {
    List<String> printed = render("    ```java\n");

    // 前导空格 > 3 不构成围栏，所以走正文行内规则（plain 会剥掉行内代码标记）；
    // 关键是**整行不会再像修复前那样被判成围栏并丢成空串**。
    assertThat(printed).hasSize(1);
    assertThat(printed.get(0)).isNotBlank().contains("java");
  }

  @Test
  @DisplayName("可见宽度：ASCII 1 列、中文/全角 2 列、组合符 0 列")
  void displayWidthCoversCommonRanges() {
    assertThat(TerminalDisplayWidth.width("abc")).isEqualTo(3);
    assertThat(TerminalDisplayWidth.width("中文")).isEqualTo(4);
    assertThat(TerminalDisplayWidth.width("｜")).isEqualTo(2);
    assertThat(TerminalDisplayWidth.width("é")).isEqualTo(1);
    assertThat(TerminalDisplayWidth.width("")).isZero();
    assertThat(TerminalDisplayWidth.width(null)).isZero();
  }

  private static List<String> render(String markdown) {
    MarkdownBlockRenderer renderer = new MarkdownBlockRenderer(false);
    return feed(renderer, markdown);
  }

  private static List<String> renderWithTty(String markdown) {
    MarkdownBlockRenderer renderer = new MarkdownBlockRenderer(true);
    return feed(renderer, markdown);
  }

  private static List<String> feed(MarkdownBlockRenderer renderer, String markdown) {
    List<String> printed = new ArrayList<>();
    for (String line : markdown.split("\n", -1)) {
      printed.addAll(renderer.acceptLine(line));
    }
    printed.addAll(renderer.flush());
    return printed;
  }

  static String stripAnsi(String value) {
    return value.replaceAll("\u001B\\[[0-9;]*m", "");
  }
}
