package com.sableos.channel.cli;

/**
 * 终端「可见宽度」计算（053）：表格列对齐只看显示列数，不看 UTF-16 长度。
 *
 * <p>取舍：不做完整的 Unicode East Asian Width 数据库（那是 1 万多行的区间表），只覆盖常用区间—— CJK 统一表意文字、扩展 A/B、假名、谚文、全角形式、CJK
 * 兼容表意文字与常见 Emoji 记 2 列； 组合附加符号（non-spacing / enclosing mark）与零宽连接符记 0 列；其余记 1 列。终端表格的典型内容
 * （中英文、数字、常见标点）都能正确对齐；生僻字符（如少量 Ambiguous 宽度的符号）按 1 列处理， 在极端字体下可能差一列，属有意取舍。
 */
final class TerminalDisplayWidth {

  /** Emoji 与杂项符号的常用区间起点：U+1F300 ~ U+1F64F。 */
  private static final int EMOJI_START = 0x1F300;

  private static final int EMOJI_END = 0x1F64F;
  private static final int EMOJI_SYMBOLS_START = 0x1F900;
  private static final int EMOJI_SYMBOLS_END = 0x1F9FF;

  /** CJK 扩展 B 及以后（U+20000 ~ U+3FFFD）。 */
  private static final int CJK_EXT_B_START = 0x20000;

  private static final int CJK_EXT_B_END = 0x3FFFD;

  /** 控制符区间：C0（U+0000 ~ U+001F）与 DEL / C1 起始（U+007F ~ U+009F）不占显示列。 */
  private static final int C0_END = 0x1F;

  private static final int DEL_START = 0x7F;
  private static final int C1_START = 0xA0;

  private static final int ZERO_WIDTH_JOINER = 0x200D;
  private static final int ZERO_WIDTH_NON_JOINER = 0x200C;
  private static final int ZERO_WIDTH_SPACE = 0x200B;
  private static final int ZERO_WIDTH_NO_BREAK_SPACE = 0xFEFF;
  private static final int VARIATION_SELECTOR_START = 0xFE00;
  private static final int VARIATION_SELECTOR_END = 0xFE0F;

  private TerminalDisplayWidth() {}

  /** 一段文本在等宽终端里占用的列数（不含 ANSI 转义；调用方传入的必须是已被识别/剥离的可见文本）。 */
  static int width(String text) {
    if (text == null || text.isEmpty()) {
      return 0;
    }
    int width = 0;
    int index = 0;
    while (index < text.length()) {
      int codePoint = text.codePointAt(index);
      width += codePointWidth(codePoint);
      index += Character.charCount(codePoint);
    }
    return width;
  }

  /** 单个码点的显示宽度：0（控制符 / 组合符 / 零宽）、1 或 2（东亚宽字符）。 */
  static int codePointWidth(int codePoint) {
    if (codePoint <= 0 || isControl(codePoint) || isZeroWidth(codePoint)) {
      return 0;
    }
    return isWide(codePoint) ? 2 : 1;
  }

  /** C0 / DEL / C1 控制符：终端不为其推进光标。 */
  private static boolean isControl(int codePoint) {
    return codePoint <= C0_END || (codePoint >= DEL_START && codePoint < C1_START);
  }

  private static boolean isZeroWidth(int codePoint) {
    int type = Character.getType(codePoint);
    if (type == Character.NON_SPACING_MARK || type == Character.ENCLOSING_MARK) {
      return true;
    }
    if (codePoint >= VARIATION_SELECTOR_START && codePoint <= VARIATION_SELECTOR_END) {
      return true;
    }
    return codePoint == ZERO_WIDTH_JOINER
        || codePoint == ZERO_WIDTH_NON_JOINER
        || codePoint == ZERO_WIDTH_SPACE
        || codePoint == ZERO_WIDTH_NO_BREAK_SPACE;
  }

  private static boolean isWide(int codePoint) {
    return inRange(codePoint, 0x1100, 0x115F) // 谚文字母
        || inRange(codePoint, 0x2E80, 0x303E) // CJK 部首 ~ CJK 符号与标点
        || inRange(codePoint, 0x3041, 0x33FF) // 假名 ~ CJK 兼容
        || inRange(codePoint, 0x3400, 0x4DBF) // CJK 扩展 A
        || inRange(codePoint, 0x4E00, 0x9FFF) // CJK 统一表意文字
        || inRange(codePoint, 0xA000, 0xA4CF) // 彝文
        || inRange(codePoint, 0xAC00, 0xD7A3) // 谚文音节
        || inRange(codePoint, 0xF900, 0xFAFF) // CJK 兼容表意文字
        || inRange(codePoint, 0xFE30, 0xFE4F) // CJK 兼容形式
        || inRange(codePoint, 0xFF00, 0xFF60) // 全角 ASCII
        || inRange(codePoint, 0xFFE0, 0xFFE6) // 全角符号
        || inRange(codePoint, EMOJI_START, EMOJI_END)
        || inRange(codePoint, EMOJI_SYMBOLS_START, EMOJI_SYMBOLS_END)
        || inRange(codePoint, CJK_EXT_B_START, CJK_EXT_B_END);
  }

  private static boolean inRange(int value, int start, int end) {
    return value >= start && value <= end;
  }
}
