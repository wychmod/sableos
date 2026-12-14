package com.sableos.channel.cli;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 轻量 Markdown 渲染（026）：交互终端用 ANSI 样式，重定向场景退化为无转义符的纯文本。
 *
 * <p>不引入任何第三方 Markdown 库；只处理标题、列表、粗体与行内代码这些模型正文里最常见的形式。
 *
 * <p><b>只负责单行的行内规则</b>（053）：围栏代码块与表格是跨行语义，由 {@code MarkdownBlockRenderer} 按块处理，
 * 本类不再对围栏行做任何特殊判定——此前的「以 ``` 开头的行返回空串」会让前导 4 个以上空格的行**静默消失**， 与「不丢字」冲突，已删除。
 */
public final class AnsiMarkdownFormatter {

  private static final String RESET = "\u001B[0m";
  private static final String BOLD = "\u001B[1m";
  private static final String CYAN_BOLD = "\u001B[1;36m";
  private static final String REVERSE = "\u001B[7m";

  private static final Pattern HEADING = Pattern.compile("^#{1,6}\\s+(.*)$");
  private static final Pattern LIST = Pattern.compile("^(\\s*)[-*]\\s+(.*)$");
  private static final Pattern BOLD_INLINE = Pattern.compile("\\*\\*(.+?)\\*\\*");
  private static final Pattern CODE_INLINE = Pattern.compile("`([^`]+)`");
  private static final Pattern HEADING_PREFIX = Pattern.compile("^#{1,6}\\s+");

  private AnsiMarkdownFormatter() {}

  /** TTY 富样式渲染一行（只套行内规则，不做任何块的判定）。 */
  public static String formatTty(String line) {
    if (line == null) {
      return "";
    }
    Matcher heading = HEADING.matcher(line);
    if (heading.matches()) {
      return CYAN_BOLD + inlineTty(heading.group(1)) + RESET;
    }
    Matcher list = LIST.matcher(line);
    if (list.matches()) {
      return list.group(1) + "• " + inlineTty(list.group(2));
    }
    return inlineTty(line);
  }

  /** 纯文本渲染一行：剥离 Markdown 标记，零 ANSI 转义（只套行内规则，不做任何块的判定）。 */
  public static String formatPlain(String line) {
    if (line == null) {
      return "";
    }
    String withoutHeading = HEADING_PREFIX.matcher(line).replaceFirst("");
    Matcher list = LIST.matcher(withoutHeading);
    String withBullet = list.matches() ? list.group(1) + "• " + list.group(2) : withoutHeading;
    return withBullet.replace("**", "").replace("`", "");
  }

  /**
   * 行内富样式（053 供块渲染器复用）：粗体 + 行内代码反显。
   *
   * @param text 单行文本
   * @return 带 ANSI 的文本；可见字符与 {@link #inlinePlain(String)} 一致
   */
  static String inlineTty(String text) {
    String bold = BOLD_INLINE.matcher(text).replaceAll(BOLD + "$1" + RESET);
    return CODE_INLINE.matcher(bold).replaceAll(REVERSE + "$1" + RESET);
  }

  /** 行内纯文本（053 供块渲染器复用）：只剥离粗体与行内代码标记，不做任何空白归一。 */
  static String inlinePlain(String text) {
    return text.replace("**", "").replace("`", "");
  }
}
