package com.sableos.channel.cli;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 终端 Markdown 块级渲染（053）：区分正文、围栏代码块与表格。
 *
 * <p>正文仍逐行走 {@link AnsiMarkdownFormatter} 的既有行内规则（标题 / 列表 / 粗体 / 行内代码）； 围栏代码块与表格是**按块**
 * 判定的——调用方先把完整行喂进来，块收尾时一次性拿到排版结果：
 *
 * <ul>
 *   <li>围栏（{@code ```} 或 {@code ~~~}，前导空格 ≤ 3）：块内**原样输出**——{@code #}、{@code **}、反引号、缩进与空行一律保留； TTY
 *       模式只给每行套一个统一颜色前缀，PLAIN 模式零 ANSI。未闭合时 {@link #flush()} 把已缓冲行原样吐出。
 *   <li>表格（连续 {@code |} 开头的行 + 第二行是分隔行）：按列对齐——每列宽度取该列**可见宽度**最大值（中文等东亚宽字符按 2 列计，见 {@link
 *       TerminalDisplayWidth}），支持 {@code :---} / {@code ---:} / {@code :---:} 三种对齐。TTY 模式表头加粗且
 *       不破坏对齐（先补齐再加样式，ANSI 不计入宽度）。
 * </ul>
 *
 * <p>线程约束：非线程安全。本类由 {@link RunEventRenderer} 在其写锁内独占使用，不跨线程共享。
 */
final class MarkdownBlockRenderer {

  /** 围栏：前导空格 ≤ 3 + 至少 3 个反引号或波浪号 + 可选信息串。 */
  private static final Pattern FENCE = Pattern.compile("^( {0,3})(`{3,}|~{3,})(.*)$");

  private static final String SPACE = " ";
  private static final String PIPE = "|";
  private static final String CODE_COLOR = "\u001B[36m";
  private static final String BOLD = "\u001B[1m";
  private static final String RESET = "\u001B[0m";
  private static final String DASH = "-";
  private static final String COLON = ":";

  /** 分隔行判定与「最小可容纳对齐冒号」的列宽门槛。 */
  private static final int MIN_TABLE_ROWS = 2;

  private static final int CENTER_MIN_WIDTH = 3;
  private static final int RIGHT_MIN_WIDTH = 2;

  /** 块状态机：正文 / 围栏代码块 / 表格。 */
  private enum BlockState {
    TEXT,
    CODE,
    TABLE
  }

  /** 单元格对齐方式，来源是分隔行。 */
  private enum Alignment {
    LEFT,
    CENTER,
    RIGHT
  }

  private final boolean tty;
  private final List<String> blockLines = new ArrayList<>();
  private BlockState state = BlockState.TEXT;
  private char fenceChar;
  private int fenceLength;

  MarkdownBlockRenderer(boolean tty) {
    this.tty = tty;
  }

  /** 当前是否正处于某个未收尾的块内（代码块或表格）。 */
  boolean inBlock() {
    return state != BlockState.TEXT;
  }

  /**
   * 接受一条完整行（不含换行符），返回该行触发的输出行（可能为空，也可能是整块排版结果）。
   *
   * @param line 一条完整逻辑行
   * @return 按顺序要打印的行；空列表表示还在缓冲
   */
  List<String> acceptLine(String line) {
    String current = line == null ? "" : line;
    if (state == BlockState.CODE) {
      return acceptCodeLine(current);
    }
    if (state == BlockState.TABLE) {
      return acceptTableLine(current);
    }
    return acceptTextLine(current);
  }

  /**
   * 收尾：把未闭合的围栏代码块按原文吐出，把已成型但未跟正文的表格排版吐出。
   *
   * @return 要打印的行；无缓冲时为空列表
   */
  List<String> flush() {
    if (state == BlockState.CODE) {
      List<String> out = new ArrayList<>();
      for (String buffered : blockLines) {
        out.add(colorizeCode(buffered));
      }
      reset();
      return out;
    }
    if (state == BlockState.TABLE) {
      List<String> out = new ArrayList<>(renderTable(blockLines));
      reset();
      return out;
    }
    return List.of();
  }

  private List<String> acceptTextLine(String line) {
    Matcher fence = FENCE.matcher(line);
    if (fence.matches()) {
      openCode(fence.group(2));
      return List.of();
    }
    if (isTableRow(line)) {
      blockLines.add(line);
      state = BlockState.TABLE;
      return List.of();
    }
    String rendered =
        tty ? AnsiMarkdownFormatter.formatTty(line) : AnsiMarkdownFormatter.formatPlain(line);
    return rendered.isEmpty() ? List.of() : List.of(rendered);
  }

  private List<String> acceptCodeLine(String line) {
    if (isClosingFence(line)) {
      List<String> out = new ArrayList<>();
      for (String buffered : blockLines) {
        out.add(colorizeCode(buffered));
      }
      reset();
      return out;
    }
    blockLines.add(line);
    return List.of();
  }

  private List<String> acceptTableLine(String line) {
    if (isTableRow(line)) {
      blockLines.add(line);
      return List.of();
    }
    List<String> out = new ArrayList<>(renderTable(blockLines));
    reset();
    out.addAll(acceptTextLine(line));
    return out;
  }

  private void openCode(String fence) {
    fenceChar = fence.charAt(0);
    fenceLength = fence.length();
    state = BlockState.CODE;
    blockLines.clear();
  }

  private boolean isClosingFence(String line) {
    String trimmed = line.trim();
    if (trimmed.length() < fenceLength) {
      return false;
    }
    for (int index = 0; index < trimmed.length(); index++) {
      if (trimmed.charAt(index) != fenceChar) {
        return false;
      }
    }
    return true;
  }

  private String colorizeCode(String line) {
    return tty ? CODE_COLOR + line + RESET : line;
  }

  private void reset() {
    state = BlockState.TEXT;
    blockLines.clear();
    fenceChar = 0;
    fenceLength = 0;
  }

  // ------------------------------------------------------------------------------------------
  // 表格
  // ------------------------------------------------------------------------------------------

  private static boolean isTableRow(String line) {
    return line.trim().startsWith(PIPE);
  }

  /**
   * 把缓冲的表格行排版成等宽列。
   *
   * <p>只有「至少两行 + 第二行是合法分隔行」才按表格排版；否则原样逐行返回（不丢字、不伪造表格）。
   */
  private List<String> renderTable(List<String> rows) {
    if (!isWellFormedTable(rows)) {
      return new ArrayList<>(rows);
    }
    List<List<String>> cells = new ArrayList<>();
    for (String row : rows) {
      cells.add(splitCells(row));
    }
    int columns = 0;
    for (List<String> row : cells) {
      columns = Math.max(columns, row.size());
    }
    List<Alignment> alignments = parseAlignments(cells.get(1), columns);
    int[] widths = columnWidths(cells, columns);
    List<String> rendered = new ArrayList<>();
    for (int index = 0; index < cells.size(); index++) {
      if (index == 1) {
        rendered.add(renderRule(widths, alignments));
        continue;
      }
      rendered.add(renderRow(cells.get(index), widths, alignments, index == 0));
    }
    return rendered;
  }

  private static boolean isWellFormedTable(List<String> rows) {
    if (rows.size() < MIN_TABLE_ROWS) {
      return false;
    }
    List<String> separator = splitCells(rows.get(1));
    if (separator.isEmpty()) {
      return false;
    }
    for (String cell : separator) {
      if (!isSeparatorCell(cell)) {
        return false;
      }
    }
    return true;
  }

  private static boolean isSeparatorCell(String cell) {
    String trimmed = cell.trim();
    if (trimmed.isEmpty()) {
      return false;
    }
    String body = trimmed;
    if (body.startsWith(COLON)) {
      body = body.substring(1);
    }
    if (body.endsWith(COLON)) {
      body = body.substring(0, body.length() - 1);
    }
    if (body.isEmpty()) {
      return false;
    }
    for (int index = 0; index < body.length(); index++) {
      if (!DASH.equals(String.valueOf(body.charAt(index)))) {
        return false;
      }
    }
    return true;
  }

  private static List<Alignment> parseAlignments(List<String> separator, int columns) {
    List<Alignment> alignments = new ArrayList<>(columns);
    for (int index = 0; index < columns; index++) {
      String cell = index < separator.size() ? separator.get(index).trim() : "";
      alignments.add(alignmentOf(cell));
    }
    return alignments;
  }

  private static Alignment alignmentOf(String cell) {
    boolean left = cell.startsWith(COLON);
    boolean right = cell.endsWith(COLON);
    if (left && right) {
      return Alignment.CENTER;
    }
    if (right) {
      return Alignment.RIGHT;
    }
    return Alignment.LEFT;
  }

  /** 按未转义的 {@code |} 切分单元格，{@code \|} 还原为字面竖线；首尾空段丢弃。 */
  private static List<String> splitCells(String row) {
    String body = row.trim();
    List<String> cells = new ArrayList<>();
    StringBuilder current = new StringBuilder();
    for (int index = 0; index < body.length(); index++) {
      char value = body.charAt(index);
      if (value == '\\' && index + 1 < body.length() && body.charAt(index + 1) == '|') {
        current.append('|');
        index++;
        continue;
      }
      if (value == '|') {
        cells.add(current.toString());
        current.setLength(0);
        continue;
      }
      current.append(value);
    }
    cells.add(current.toString());
    if (!cells.isEmpty() && cells.get(0).isBlank()) {
      cells.remove(0);
    }
    if (!cells.isEmpty() && cells.get(cells.size() - 1).isBlank()) {
      cells.remove(cells.size() - 1);
    }
    return cells;
  }

  private static int[] columnWidths(List<List<String>> rows, int columns) {
    int[] widths = new int[columns];
    for (List<String> row : rows) {
      for (int index = 0; index < row.size(); index++) {
        int visible = TerminalDisplayWidth.width(visibleText(row.get(index)));
        widths[index] = Math.max(widths[index], visible);
      }
    }
    for (int index = 0; index < columns; index++) {
      widths[index] = Math.max(widths[index], 1);
    }
    return widths;
  }

  private static String visibleText(String cell) {
    return AnsiMarkdownFormatter.inlinePlain(cell.trim());
  }

  private String renderRow(
      List<String> cells, int[] widths, List<Alignment> alignments, boolean header) {
    StringBuilder row = new StringBuilder(PIPE);
    for (int index = 0; index < widths.length; index++) {
      String raw = index < cells.size() ? cells.get(index).trim() : "";
      String padded = pad(raw, widths[index], alignments.get(index));
      row.append(SPACE).append(header ? headerStyle(padded) : padded).append(SPACE).append(PIPE);
    }
    return row.toString();
  }

  private String renderRule(int[] widths, List<Alignment> alignments) {
    StringBuilder rule = new StringBuilder(PIPE);
    for (int index = 0; index < widths.length; index++) {
      rule.append(SPACE)
          .append(ruleCell(widths[index], alignments.get(index)))
          .append(SPACE)
          .append(PIPE);
    }
    return rule.toString();
  }

  /**
   * 分隔行单元格：必须与数据列**同宽**（含对齐冒号），否则表格右侧边框会参差。
   *
   * <p>右对齐 {@code ----:}、居中 {@code :---:}、左对齐 {@code -----}；列宽不足以容纳冒号时退化为纯横线。
   */
  private String ruleCell(int width, Alignment alignment) {
    if (alignment == Alignment.CENTER && width >= CENTER_MIN_WIDTH) {
      return COLON + DASH.repeat(width - 2) + COLON;
    }
    if (alignment == Alignment.RIGHT && width >= RIGHT_MIN_WIDTH) {
      return DASH.repeat(width - 1) + COLON;
    }
    return DASH.repeat(width);
  }

  /** 按可见宽度补齐；TTY 下把行内标记换成样式，补齐以可见宽度为准，ANSI 不计入宽度。 */
  private String pad(String raw, int width, Alignment alignment) {
    String visible = visibleText(raw);
    String styled = tty ? AnsiMarkdownFormatter.inlineTty(raw) : visible;
    int padding = Math.max(0, width - TerminalDisplayWidth.width(visible));
    return switch (alignment) {
      case RIGHT -> SPACE.repeat(padding) + styled;
      case CENTER -> {
        int left = padding / 2;
        yield SPACE.repeat(left) + styled + SPACE.repeat(padding - left);
      }
      default -> styled + SPACE.repeat(padding);
    };
  }

  private String headerStyle(String value) {
    return tty ? BOLD + value + RESET : value;
  }
}
