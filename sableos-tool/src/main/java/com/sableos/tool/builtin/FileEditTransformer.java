package com.sableos.tool.builtin;

import java.util.ArrayList;
import java.util.List;

/**
 * 文件写入 / 编辑的纯内存内容变换（025 抽出）。
 *
 * <p>抽成独立类是为了让 {@code FileTools}（真正写盘）与 {@code FileTargetVersionResolver}（022 审批前算绑定指纹）共用<b>同一份</b>
 * 变换逻辑——两处各写一套必然漂移，审批就会对着一份与实际写入不同的 diff 放行。
 *
 * <p>全部失败都是 {@link IllegalArgumentException}（被 {@code ToolExecutor} 收成失败结果），且<b>不写盘</b>：多编辑全有或全无。
 *
 * <p><b>038</b>：匹配失败给出可操作的定位提示（三种互斥情形 + 候选行号，US1），成功回执报告替换位置与行数变化（US2）。定位口径是 <b>按行比对</b>——旧文本首行
 * {@code strip()} 后与文件各行 {@code strip()} 后相等即视为候选，不做模糊匹配；行号一律 1 起算， 与 {@code read_file} 一致。
 */
public final class FileEditTransformer {

  /** multi_edit 一次调用允许的编辑条数。空列表或超过此数直接拒绝，避免一次塞爆审计。 */
  public static final int MAX_EDITS = 50;

  /** 失败提示 / replaceAll 位置里单次最多回传的行号数：够模型定位，又不把整份文件的行号倒进上下文。 */
  static final int MAX_CANDIDATE_LINES = 5;

  /** 提示里回显的旧文本首行最大长度，超出截断。 */
  private static final int MAX_SNIPPET_CHARS = 60;

  private FileEditTransformer() {}

  /** write_file：内容即写后全文。 */
  public static String writeContent(String content) {
    return content == null ? "" : content;
  }

  /** edit_file：{@code oldString} 必须在当前文本里唯一出现，否则拒绝（多处匹配会改错地方）。 */
  public static String applyEdit(String before, String oldString, String newString) {
    return apply(before, oldString, newString).content();
  }

  /**
   * edit_file 的完整结果：写后全文 + 替换前的行范围 + 旧 / 新片段行数（US2 回执用）。
   *
   * <p>失败分支与 {@link #applyEdit} 完全一致：三条互不相同的可操作提示，且本方法不产生任何写盘副作用。
   */
  public static EditResult apply(String before, String oldString, String newString) {
    String source = before == null ? "" : before;
    if (oldString == null || oldString.isEmpty()) {
      throw new IllegalArgumentException("原文本为空，无法定位编辑点");
    }
    int first = source.indexOf(oldString);
    if (first < 0) {
      throw new IllegalArgumentException(missMessage(source, oldString));
    }
    // 唯一性口径与 025 保持一致：从 first+1 再找一次，重叠出现（如 "aaa" 里的 "aa"）同样算多处。
    if (source.indexOf(oldString, first + 1) >= 0) {
      throw new IllegalArgumentException(
          ambiguousMessage(source, oldString, overlappingStarts(source, oldString)));
    }
    String replacement = newString == null ? "" : newString;
    EditOccurrence occurrence = occurrenceAt(source, first, oldString.length());
    String updated =
        source.substring(0, first) + replacement + source.substring(first + oldString.length());
    return new EditResult(updated, occurrence, lineCount(oldString), lineCount(replacement));
  }

  /**
   * multi_edit：按顺序应用全部编辑，任一失败直接抛出，调用方不得写盘。
   *
   * @return 写后全文与每条编辑的定位明细
   */
  public static MultiEditResult applyMultiEdit(String before, List<FileTools.Edit> edits) {
    rejectEditCount(edits);
    String current = before == null ? "" : before;
    List<EditReceipt> receipts = new ArrayList<>(edits.size());
    for (int i = 0; i < edits.size(); i++) {
      Applied applied = applyOne(current, edits.get(i), i + 1);
      current = applied.content();
      receipts.add(applied.receipt());
    }
    return new MultiEditResult(current, receipts);
  }

  /** 空列表或超过 {@link #MAX_EDITS} 直接拒绝。 */
  public static void rejectEditCount(List<FileTools.Edit> edits) {
    if (edits == null || edits.isEmpty()) {
      throw new IllegalArgumentException("edits 为空，拒绝执行（允许 1~" + MAX_EDITS + " 条）");
    }
    if (edits.size() > MAX_EDITS) {
      throw new IllegalArgumentException(
          "edits 超过 " + MAX_EDITS + " 条上限，实际为 " + edits.size() + " 条");
    }
  }

  /**
   * edit_file 的成功回执：路径 + 替换前行范围 + 旧 / 新片段行数 + 回读参数。
   *
   * <p>结构固定（每行一个 {@code 键: 值}），模型可直接按行解析；行号 1 起算，{@code offset} / {@code limit} 可直接交给 {@code
   * read_file}。
   */
  public static String formatEditResult(String path, EditResult result) {
    EditOccurrence occurrence = result.occurrence();
    StringBuilder out = new StringBuilder();
    out.append("已编辑: ")
        .append(path)
        .append("\n位置: ")
        .append(lineRange(occurrence.startLine(), occurrence.endLine()))
        .append("（替换前，1 起算）")
        .append("\n行数: 旧片段 ")
        .append(result.oldLineCount())
        .append(" 行 → 新片段 ")
        .append(result.newLineCount())
        .append(" 行（")
        .append(lineDelta(result.newLineCount() - result.oldLineCount()))
        .append('）');
    appendReadBack(out, occurrence.startLine(), result.newLineCount());
    return out.toString();
  }

  /**
   * multi_edit 的成功回执：{@code 已编辑 N 处} 的 N 是 edit 条数；每条再给出替换次数、位置与行数。
   *
   * <p>行数按<b>该条 edit 应用前</b>的文本计算，与「后一条看到前一条改完的文本」的语义一致。
   */
  public static String formatMultiEditResult(String path, MultiEditResult result) {
    List<EditReceipt> receipts = result.receipts();
    StringBuilder out = new StringBuilder();
    out.append("已编辑 ").append(receipts.size()).append(" 处: ").append(path);
    for (int i = 0; i < receipts.size(); i++) {
      EditReceipt receipt = receipts.get(i);
      out.append('\n')
          .append("第 ")
          .append(i + 1)
          .append(" 个 edit 替换 ")
          .append(receipt.replacements())
          .append(" 次");
      if (receipt.replacements() > 1) {
        // replaceAll：行数按「每处」计，位置列出各处的范围。
        out.append("（每处）");
      }
      out.append("，位置 ")
          .append(lineRanges(receipt.occurrences()))
          .append("，行数 ")
          .append(receipt.oldLineCount())
          .append(" → ")
          .append(receipt.newLineCount())
          .append(" 行");
    }
    out.append("\n位置按各 edit 应用前的文件内容计算（1 起算，可直接用于 read_file 回读）");
    return out.toString();
  }

  private static Applied applyOne(String content, FileTools.Edit edit, int index) {
    if (edit == null || edit.oldString() == null || edit.oldString().isEmpty()) {
      throw new IllegalArgumentException("第 " + index + " 个 edit 空 oldString");
    }
    String oldString = edit.oldString();
    // 缺省新文本视为删掉这段：模型省略 newString 时仍是一次明确替换，不是失败。
    String newString = edit.newString() == null ? "" : edit.newString();
    int first = content.indexOf(oldString);
    if (first < 0) {
      throw new IllegalArgumentException(
          "第 " + index + " 个 edit " + missMessage(content, oldString));
    }
    boolean replaceAll = Boolean.TRUE.equals(edit.replaceAll());
    // 与 edit_file 同一唯一性口径：从 first+1 再找一次，重叠出现也算多处。
    if (!replaceAll && content.indexOf(oldString, first + 1) >= 0) {
      throw new IllegalArgumentException(
          "第 "
              + index
              + " 个 edit "
              + ambiguousMessage(content, oldString, overlappingStarts(content, oldString)));
    }
    List<Integer> starts = replaceAll ? nonOverlappingStarts(content, oldString) : List.of(first);
    List<EditOccurrence> occurrences = new ArrayList<>(starts.size());
    for (int start : starts) {
      occurrences.add(occurrenceAt(content, start, oldString.length()));
    }
    EditReceipt receipt =
        new EditReceipt(starts.size(), occurrences, lineCount(oldString), lineCount(newString));
    return new Applied(content.replace(oldString, newString), receipt);
  }

  // ---------- 038 US1：失败定位 ----------

  /**
   * 未命中：首行有候选行时给候选行号 + 回读指引；完全无候选时明确「无候选」并给另一条指引。
   *
   * <p>两条文案前缀不同（{@code 整段不匹配} / {@code 无候选}），模型可据此判断该「换一段旧文本」还是「文件根本不对」。
   */
  private static String missMessage(String source, String oldString) {
    String firstLine = firstLineOf(oldString);
    List<Integer> candidates = candidateLines(source, firstLine);
    if (candidates.isEmpty()) {
      return "原文本在文件中未找到（无候选）: 旧文本首行「"
          + snippet(firstLine)
          + "」在该文件中没有任何一行与之相同"
          + "\n下一步: 先用 read_file 读取目标文件，确认路径与文本（含缩进、换行、全角半角）后重试";
    }
    return "原文本在文件中未找到（整段不匹配）: 旧文本首行「"
        + snippet(firstLine)
        + "」在文件中有相同行，但整段文本对不上"
        + "\n候选行号: "
        + lineList(candidates)
        + "\n下一步: 先用 read_file 回读上述行，从源码重新选取旧文本（含缩进、空行、逐字一致）后重试";
  }

  /** 多处命中：列出各处匹配所在行号 + 扩大前后文的指引。 */
  private static String ambiguousMessage(String source, String oldString, List<Integer> starts) {
    List<Integer> lines = new ArrayList<>(starts.size());
    for (int start : starts) {
      lines.add(lineOf(source, start));
    }
    String message = "原文本在文件中出现多次（多处匹配）: 无法定位唯一编辑点" + "\n匹配行号: " + lineList(lines);
    if (lines.stream().distinct().count() == 1) {
      // 同一行内多处：多带几行上下文没有意义，必须换更长的旧文本。
      return message + "\n下一步: 这些匹配都在第 " + lines.get(0) + " 行内，扩大前后文无效，请改用更长、更具体的旧文本（含更多字符）再重试";
    }
    return message + "\n下一步: 扩大前后文（多带几行上下文）直到在文件中唯一匹配，再重试";
  }

  /** 行级候选：旧文本首行 {@code strip()} 后与文件各行 {@code strip()} 后相等即候选（特殊字符 {@code \t} 与缩进差异也算同 行）。 */
  private static List<Integer> candidateLines(String source, String firstLine) {
    List<Integer> lines = new ArrayList<>();
    String needle = firstLine.strip();
    if (needle.isEmpty()) {
      // 首行是空白行时「所有空行都相等」没有定位价值，按无候选处理。
      return lines;
    }
    int lineNumber = 1;
    int start = 0;
    while (start <= source.length()) {
      int newline = source.indexOf('\n', start);
      int end = newline < 0 ? source.length() : newline;
      if (source.substring(start, end).strip().equals(needle)) {
        lines.add(lineNumber);
      }
      if (newline < 0) {
        break;
      }
      start = newline + 1;
      lineNumber++;
    }
    return lines;
  }

  private static String firstLineOf(String text) {
    int newline = text.indexOf('\n');
    return newline < 0 ? text : text.substring(0, newline);
  }

  /** 候选行号的固定格式：{@code 3, 17（共 2 处）}；超过上限时标出「仅列前 5 个」。 */
  private static String lineList(List<Integer> lines) {
    StringBuilder out = new StringBuilder();
    int shown = Math.min(lines.size(), MAX_CANDIDATE_LINES);
    for (int i = 0; i < shown; i++) {
      if (i > 0) {
        out.append(", ");
      }
      out.append(lines.get(i));
    }
    out.append("（共 ").append(lines.size()).append(" 处");
    if (shown < lines.size()) {
      out.append("，仅列前 ").append(MAX_CANDIDATE_LINES).append(" 个");
    }
    return out.append('）').toString();
  }

  /** 提示里回显的文本片段：去首尾空白、压成一行、超长截断。 */
  private static String snippet(String text) {
    String flat = text.strip();
    if (flat.isEmpty()) {
      return "（空白行）";
    }
    return flat.length() <= MAX_SNIPPET_CHARS ? flat : flat.substring(0, MAX_SNIPPET_CHARS) + "…";
  }

  // ---------- 038 US2：位置与行数 ----------

  /** 回读参数：新片段为空（纯删除）时不能再给 {@code limit}，改为指向删除位置之后的内容。 */
  private static void appendReadBack(StringBuilder out, int startLine, int newLineCount) {
    if (newLineCount == 0) {
      out.append("\n回读: 该范围内容已删除，可用 read_file offset=").append(startLine).append(" 查看后续内容");
      return;
    }
    out.append("\n回读: read_file offset=")
        .append(startLine)
        .append(" limit=")
        .append(newLineCount)
        .append("（替换后内容所在范围）");
  }

  /** 单个编辑的命中范围：{@code 第 3-5 行}；起止相同时写 {@code 第 3 行}。 */
  private static String lineRange(int startLine, int endLine) {
    return startLine == endLine ? "第 " + startLine + " 行" : "第 " + startLine + "-" + endLine + " 行";
  }

  /** replaceAll 时的多处范围：{@code 第 1、3、5 行}（同一行内的多处合并显示），超过上限标注。 */
  private static String lineRanges(List<EditOccurrence> occurrences) {
    List<String> ranges = new ArrayList<>();
    for (EditOccurrence occurrence : occurrences) {
      String range = lineRange(occurrence.startLine(), occurrence.endLine());
      if (ranges.isEmpty() || !ranges.get(ranges.size() - 1).equals(range)) {
        ranges.add(range);
      }
    }
    int shown = Math.min(ranges.size(), MAX_CANDIDATE_LINES);
    StringBuilder out = new StringBuilder(String.join("、", ranges.subList(0, shown)));
    if (shown < ranges.size()) {
      out.append("（共 ")
          .append(ranges.size())
          .append(" 处位置，仅列前 ")
          .append(MAX_CANDIDATE_LINES)
          .append(" 个）");
    }
    return out.toString();
  }

  /** 行数变化：{@code +2 行} / {@code -1 行} / {@code 行数不变}。 */
  private static String lineDelta(int delta) {
    if (delta == 0) {
      return "行数不变";
    }
    return (delta > 0 ? "+" : "") + delta + " 行";
  }

  /** 片段行数：末尾有换行符时行数 = 换行符个数（{@code "a\n"} 占 1 行），否则 = 换行符个数 + 1；空串为 0 行（纯删除）。 */
  static int lineCount(String text) {
    if (text == null || text.isEmpty()) {
      return 0;
    }
    int newlines = 0;
    for (int i = 0; i < text.length(); i++) {
      if (text.charAt(i) == '\n') {
        newlines++;
      }
    }
    return text.charAt(text.length() - 1) == '\n' ? newlines : newlines + 1;
  }

  /** 偏移所在的行号（1 起算）。 */
  private static int lineOf(String text, int index) {
    int line = 1;
    for (int i = 0; i < index; i++) {
      if (text.charAt(i) == '\n') {
        line++;
      }
    }
    return line;
  }

  private static EditOccurrence occurrenceAt(String text, int start, int length) {
    return new EditOccurrence(lineOf(text, start), lineOf(text, start + length - 1));
  }

  /**
   * 所有出现位置（含重叠），只服务于<b>多处命中</b>的提示：既然已经判为多处，就必须把用户需要缩小的位置都列出来。
   *
   * <p>步长 1 与 {@code indexOf(old, first + 1)} 的唯一性口径同源（{@code "aaa"} 里找 {@code "aa"} 得 1, 2）。
   */
  private static List<Integer> overlappingStarts(String content, String needle) {
    List<Integer> starts = new ArrayList<>();
    int from = 0;
    while (from <= content.length() - needle.length()) {
      int found = content.indexOf(needle, from);
      if (found < 0) {
        break;
      }
      starts.add(found);
      from = found + 1;
    }
    return starts;
  }

  /** 替换实际发生的位置：{@code String.replace} 是非重叠的，回执必须按同一口径报位置。 */
  private static List<Integer> nonOverlappingStarts(String content, String needle) {
    List<Integer> starts = new ArrayList<>();
    int from = 0;
    int step = needle.length();
    while (from <= content.length() - step) {
      int found = content.indexOf(needle, from);
      if (found < 0) {
        break;
      }
      starts.add(found);
      from = found + step;
    }
    return starts;
  }

  /** edit_file 的内存结果：写后全文 + 替换前的行范围 + 旧 / 新片段行数。 */
  public record EditResult(
      String content, EditOccurrence occurrence, int oldLineCount, int newLineCount) {}

  /** 一处命中的行范围（1 起算，含首尾行）。 */
  public record EditOccurrence(int startLine, int endLine) {}

  /** 单条 edit 的定位明细：替换次数、每处命中的行范围、旧 / 新片段行数。 */
  public record EditReceipt(
      int replacements, List<EditOccurrence> occurrences, int oldLineCount, int newLineCount) {

    /** 防御性拷贝：内部列表不与调用方共享（构造与访问两侧都不可变）。 */
    public EditReceipt {
      occurrences = List.copyOf(occurrences);
    }
  }

  /**
   * multi_edit 的内存结果。
   *
   * @param content 写后全文
   * @param receipts 每条编辑的定位明细，顺序与入参一致
   */
  public record MultiEditResult(String content, List<EditReceipt> receipts) {

    /** 防御性拷贝：内部列表不与调用方共享（构造与访问两侧都不可变）。 */
    public MultiEditResult {
      receipts = List.copyOf(receipts);
    }
  }

  private record Applied(String content, EditReceipt receipt) {}
}
