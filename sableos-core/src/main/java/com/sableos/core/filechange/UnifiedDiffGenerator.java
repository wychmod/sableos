package com.sableos.core.filechange;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;

/**
 * 轻量确定性统一 diff 与指纹计算（025）。不引入第三方库。
 *
 * <p>指纹口径：{@code SHA-256(规范统一 diff + SEP + 变更后字节的 SHA-256 hex)}，与 022 审批绑定值严格一致。 超过 LCS
 * 规模上限的文件退化为「全量替换」单块 diff——仍然确定，但不做逐行对齐。
 */
public final class UnifiedDiffGenerator {

  private static final int CONTEXT_LINES = 3;
  private static final long MAX_LCS_CELLS = 1_000_000L;
  private static final String SEPARATOR = "\u001f";
  private static final String SHA_256 = "SHA-256";
  private static final char[] HEX = "0123456789abcdef".toCharArray();

  /**
   * 截断标记（042 起对外可见）。
   *
   * <p>{@link #truncatePreview} 的契约是「截断后追加固定标记，保证可识别」——标记不公开，调用方就只能靠字符串猜测， 「可识别」这条承诺在调用方一侧不成立。042
   * 的审批 diff 预览（前后端各判一次）是本常量的第一个外部消费者。
   *
   * <p><b>不要改文本</b>：它是写进 {@code run_interactions.prompt_payload_json} 的数据，改动会让历史载荷失去可识别性。
   */
  public static final String TRUNCATION_MARKER = "\n... [diff preview truncated]\n";

  private UnifiedDiffGenerator() {}

  /** 渲染统一 diff（{@code before} / {@code after} 为 {@code null} 表示文件不存在）。 */
  public static String render(String displayPath, String before, String after) {
    List<String> left = lines(before);
    List<String> right = lines(after);
    List<Op> ops = diff(left, right);
    StringBuilder out = new StringBuilder();
    out.append("--- a/").append(displayPath).append('\n');
    out.append("+++ b/").append(displayPath).append('\n');
    appendHunks(out, ops);
    return out.toString();
  }

  /**
   * 变更指纹：与 {@link #render} 同源，022 审批绑定与审计列共用同一口径。
   *
   * @param before 写前全文，{@code null} 表示不存在
   * @param after 写后全文，{@code null} 表示删除
   */
  public static String fingerprint(String displayPath, String before, String after) {
    return fingerprintFromDiff(render(displayPath, before, after), after);
  }

  /**
   * 已渲染 diff 的指纹：与 {@link #fingerprint} 同口径，供「已经算过 diff」的调用方省一次渲染。
   *
   * <p>042 的审批预览同时要 diff 文本与指纹；两处各调一次 {@code render} 会在大文件上把 LCS 跑两遍。
   *
   * @param diff 已由 {@link #render} 渲染出的文本
   * @param after 写后全文，{@code null} 表示删除
   */
  public static String fingerprintFromDiff(String diff, String after) {
    String afterHash =
        sha256Hex(after == null ? new byte[0] : after.getBytes(StandardCharsets.UTF_8));
    return sha256Hex((diff + SEPARATOR + afterHash).getBytes(StandardCharsets.UTF_8));
  }

  /** 按字节上限截断预览（截断后追加固定标记，保证可识别）。 */
  public static String truncatePreview(String diff, int maxBytes) {
    if (diff == null) {
      return null;
    }
    byte[] raw = diff.getBytes(StandardCharsets.UTF_8);
    if (raw.length <= maxBytes) {
      return diff;
    }
    int keep = Math.max(0, maxBytes - TRUNCATION_MARKER.getBytes(StandardCharsets.UTF_8).length);
    return new String(raw, 0, keep, StandardCharsets.UTF_8) + TRUNCATION_MARKER;
  }

  /** SHA-256 hex。 */
  public static String sha256Hex(byte[] bytes) {
    try {
      byte[] digest = MessageDigest.getInstance(SHA_256).digest(bytes);
      char[] out = new char[digest.length * 2];
      for (int i = 0; i < digest.length; i++) {
        int value = digest[i] & 0xFF;
        out[i * 2] = HEX[value >>> 4];
        out[i * 2 + 1] = HEX[value & 0x0F];
      }
      return new String(out);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("JDK 缺少 SHA-256 实现", e);
    }
  }

  private static void appendHunks(StringBuilder out, List<Op> ops) {
    for (int[] run : mergeRuns(changeRuns(ops))) {
      int from = Math.max(0, run[0] - CONTEXT_LINES);
      int to = Math.min(ops.size(), run[1] + CONTEXT_LINES);
      out.append("@@ -")
          .append(1 + countSide(ops, 0, from, OpType.DELETE))
          .append(',')
          .append(countSide(ops, from, to, OpType.DELETE))
          .append(" +")
          .append(1 + countSide(ops, 0, from, OpType.INSERT))
          .append(',')
          .append(countSide(ops, from, to, OpType.INSERT))
          .append(" @@\n");
      for (int k = from; k < to; k++) {
        appendLine(out, ops.get(k));
      }
    }
  }

  private static void appendLine(StringBuilder out, Op op) {
    char prefix = op.type == OpType.EQUAL ? ' ' : op.type == OpType.DELETE ? '-' : '+';
    out.append(prefix).append(op.text).append('\n');
  }

  /** 一侧行数：EQUAL 与该侧专属操作都计入。 */
  private static int countSide(List<Op> ops, int from, int to, OpType sideType) {
    int count = 0;
    for (int i = from; i < to; i++) {
      OpType type = ops.get(i).type;
      if (type == OpType.EQUAL || type == sideType) {
        count++;
      }
    }
    return count;
  }

  private static List<int[]> changeRuns(List<Op> ops) {
    List<int[]> runs = new ArrayList<>();
    int i = 0;
    while (i < ops.size()) {
      if (ops.get(i).type == OpType.EQUAL) {
        i++;
        continue;
      }
      int start = i;
      while (i < ops.size() && ops.get(i).type != OpType.EQUAL) {
        i++;
      }
      runs.add(new int[] {start, i});
    }
    return runs;
  }

  private static List<int[]> mergeRuns(List<int[]> runs) {
    List<int[]> merged = new ArrayList<>();
    for (int[] run : runs) {
      if (!merged.isEmpty()) {
        int[] previous = merged.get(merged.size() - 1);
        if (run[0] - previous[1] <= CONTEXT_LINES * 2) {
          previous[1] = run[1];
          continue;
        }
      }
      merged.add(new int[] {run[0], run[1]});
    }
    return merged;
  }

  private static List<String> lines(String text) {
    if (text == null || text.isEmpty()) {
      return List.of();
    }
    String[] raw = text.split("\n", -1);
    List<String> out = new ArrayList<>(raw.length);
    for (int i = 0; i < raw.length; i++) {
      String line = raw[i].endsWith("\r") ? raw[i].substring(0, raw[i].length() - 1) : raw[i];
      boolean trailingEmpty = i == raw.length - 1 && line.isEmpty();
      if (!trailingEmpty) {
        out.add(line);
      }
    }
    return out;
  }

  private static List<Op> diff(List<String> left, List<String> right) {
    if ((long) left.size() * right.size() > MAX_LCS_CELLS) {
      return replaceAll(left, right);
    }
    int[][] lcs = lcsTable(left, right);
    List<Op> ops = new ArrayList<>();
    int i = 0;
    int j = 0;
    while (i < left.size() && j < right.size()) {
      if (left.get(i).equals(right.get(j))) {
        ops.add(new Op(OpType.EQUAL, left.get(i)));
        i++;
        j++;
      } else if (lcs[i + 1][j] >= lcs[i][j + 1]) {
        ops.add(new Op(OpType.DELETE, left.get(i)));
        i++;
      } else {
        ops.add(new Op(OpType.INSERT, right.get(j)));
        j++;
      }
    }
    while (i < left.size()) {
      ops.add(new Op(OpType.DELETE, left.get(i++)));
    }
    while (j < right.size()) {
      ops.add(new Op(OpType.INSERT, right.get(j++)));
    }
    return ops;
  }

  private static int[][] lcsTable(List<String> left, List<String> right) {
    int[][] lcs = new int[left.size() + 1][right.size() + 1];
    for (int i = left.size() - 1; i >= 0; i--) {
      for (int j = right.size() - 1; j >= 0; j--) {
        lcs[i][j] =
            left.get(i).equals(right.get(j))
                ? lcs[i + 1][j + 1] + 1
                : Math.max(lcs[i + 1][j], lcs[i][j + 1]);
      }
    }
    return lcs;
  }

  private static List<Op> replaceAll(List<String> left, List<String> right) {
    List<Op> ops = new ArrayList<>(left.size() + right.size());
    for (String line : left) {
      ops.add(new Op(OpType.DELETE, line));
    }
    for (String line : right) {
      ops.add(new Op(OpType.INSERT, line));
    }
    return ops;
  }

  private enum OpType {
    EQUAL,
    DELETE,
    INSERT
  }

  private record Op(OpType type, String text) {}
}
