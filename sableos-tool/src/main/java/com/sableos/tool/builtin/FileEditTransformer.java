package com.sableos.tool.builtin;

import java.util.List;

/**
 * 文件写入 / 编辑的纯内存内容变换（025 抽出）。
 *
 * <p>抽成独立类是为了让 {@code FileTools}（真正写盘）与 {@code FileTargetVersionResolver}（022 审批前算绑定指纹）共用<b>同一份</b>
 * 变换逻辑——两处各写一套必然漂移，审批就会对着一份与实际写入不同的 diff 放行。
 *
 * <p>全部失败都是 {@link IllegalArgumentException}（被 {@code ToolExecutor} 收成失败结果），且<b>不写盘</b>：多编辑全有或全无。
 */
public final class FileEditTransformer {

  /** multi_edit 一次调用允许的编辑条数。空列表或超过此数直接拒绝，避免一次塞爆审计。 */
  public static final int MAX_EDITS = 50;

  private FileEditTransformer() {}

  /** write_file：内容即写后全文。 */
  public static String writeContent(String content) {
    return content == null ? "" : content;
  }

  /** edit_file：{@code oldString} 必须在当前文本里唯一出现，否则拒绝（多处匹配会改错地方）。 */
  public static String applyEdit(String before, String oldString, String newString) {
    if (oldString == null || oldString.isEmpty()) {
      throw new IllegalArgumentException("原文本为空，无法定位编辑点");
    }
    int first = before.indexOf(oldString);
    if (first < 0) {
      throw new IllegalArgumentException("原文本在文件中未找到");
    }
    if (before.indexOf(oldString, first + 1) >= 0) {
      throw new IllegalArgumentException("原文本在文件中出现多次，无法定位唯一编辑点");
    }
    return before.replace(oldString, newString == null ? "" : newString);
  }

  /**
   * multi_edit：按顺序应用全部编辑，任一失败直接抛出，调用方不得写盘。
   *
   * @return 写后全文与每条编辑的实际替换次数
   */
  public static MultiEditResult applyMultiEdit(String before, List<FileTools.Edit> edits) {
    rejectEditCount(edits);
    int[] counts = new int[edits.size()];
    String current = before;
    for (int i = 0; i < edits.size(); i++) {
      Applied applied = applyOne(current, edits.get(i), i + 1);
      current = applied.content();
      counts[i] = applied.replacements();
    }
    return new MultiEditResult(current, counts);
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

  /** {@code 已编辑 N 处} 的 N 是 edit 条数；每一行再给出该条实际替换了几次。 */
  public static String formatMultiEditResult(String path, int[] counts) {
    StringBuilder out = new StringBuilder();
    out.append("已编辑 ").append(counts.length).append(" 处: ").append(path);
    for (int i = 0; i < counts.length; i++) {
      out.append('\n')
          .append("第 ")
          .append(i + 1)
          .append(" 个 edit 替换 ")
          .append(counts[i])
          .append(" 次");
    }
    return out.toString();
  }

  private static Applied applyOne(String content, FileTools.Edit edit, int index) {
    if (edit == null || edit.oldString() == null || edit.oldString().isEmpty()) {
      throw new IllegalArgumentException("第 " + index + " 个 edit 空 oldString");
    }
    String oldString = edit.oldString();
    // 缺省新文本视为删掉这段：模型省略 newString 时仍是一次明确替换，不是失败。
    String newString = edit.newString() == null ? "" : edit.newString();
    int count = countOccurrences(content, oldString);
    if (count == 0) {
      throw new IllegalArgumentException("第 " + index + " 个 edit 未找到原文本");
    }
    boolean replaceAll = Boolean.TRUE.equals(edit.replaceAll());
    if (!replaceAll && count > 1) {
      throw new IllegalArgumentException(
          "第 "
              + index
              + " 个 edit 多处匹配：原文本出现 "
              + count
              + " 次，第 2 次出现于偏移 "
              + secondOccurrence(content, oldString)
              + "，未开启 replaceAll");
    }
    int replacements = replaceAll ? count : 1;
    return new Applied(content.replace(oldString, newString), replacements);
  }

  /** 不重叠出现次数。空 needle 由调用方提前拒绝，这里的步长至少为 1。 */
  private static int countOccurrences(String content, String needle) {
    int count = 0;
    int from = 0;
    int step = needle.length();
    while (from <= content.length() - step) {
      int found = content.indexOf(needle, from);
      if (found < 0) {
        return count;
      }
      count++;
      from = found + step;
    }
    return count;
  }

  private static int secondOccurrence(String content, String needle) {
    int first = content.indexOf(needle);
    return content.indexOf(needle, first + needle.length());
  }

  /**
   * multi_edit 的内存结果。
   *
   * @param content 写后全文
   * @param counts 每条编辑的实际替换次数
   */
  public record MultiEditResult(String content, int[] counts) {

    /** 防御性拷贝：内部数组不与调用方共享（构造与访问两侧都克隆）。 */
    public MultiEditResult {
      counts = counts == null ? new int[0] : counts.clone();
    }

    @Override
    public int[] counts() {
      return counts.clone();
    }
  }

  private record Applied(String content, int replacements) {}
}
