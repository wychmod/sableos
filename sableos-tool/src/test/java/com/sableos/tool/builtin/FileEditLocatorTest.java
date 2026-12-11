package com.sableos.tool.builtin;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sableos.tool.sandbox.PermissiveSandbox;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 038 的用户故事验收：匹配失败的定位提示（US1）与成功回执的修改位置（US2）。
 *
 * <p>三种失败情形的文案必须<b>互不相同且各自可操作</b>，任何失败都零写入；成功回执的行号 / 行数必须与实际 diff 一致，并能据此回读。
 */
class FileEditLocatorTest {

  private final FileTools tools = new FileTools(new PermissiveSandbox());

  // ---------- US1：匹配失败给可操作提示 ----------

  @Test
  @DisplayName("US1-1 首行有候选、整段不符：给候选行号与 read_file 回读指引，文件逐字节不变")
  void firstLineCandidateWholeMismatch(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("A.java");
    Files.writeString(file, "class A {\n  void run() {\n  }\n}\n");
    byte[] before = Files.readAllBytes(file);

    IllegalArgumentException ex =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                tools.editFile(
                    file.toString(), "  void run() {\n    body();\n  }\n", "  void run() { }"));

    String message = ex.getMessage();
    assertTrue(message.contains("原文本在文件中未找到（整段不匹配）"), message);
    assertTrue(message.contains("候选行号: 2（共 1 处）"), message);
    assertTrue(message.contains("先用 read_file 回读"), "必须给出回读指引: " + message);
    assertTrue(message.contains("从源码重新选取旧文本"), message);
    assertTrue(message.endsWith("\n路径: " + file), "路径另起一行，不接在指引句尾: " + message);
    assertArrayEquals(before, Files.readAllBytes(file), "失败必须零写入");
  }

  @Test
  @DisplayName("US1-2 整段多处匹配：给各匹配行号与「扩大前后文」指引，文件逐字节不变")
  void multipleMatchesReportLineNumbers(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("counter.txt");
    Files.writeString(file, "value = 1;\ntotal += value;\nvalue = 1;\n");
    byte[] before = Files.readAllBytes(file);

    IllegalArgumentException ex =
        assertThrows(
            IllegalArgumentException.class,
            () -> tools.editFile(file.toString(), "value = 1;", "value = 2;"));

    String message = ex.getMessage();
    assertTrue(message.contains("原文本在文件中出现多次（多处匹配）"), message);
    assertTrue(message.contains("匹配行号: 1, 3（共 2 处）"), message);
    assertTrue(message.contains("扩大前后文"), message);
    assertArrayEquals(before, Files.readAllBytes(file), "失败必须零写入");
  }

  @Test
  @DisplayName("US1-3 完全无候选：明确「未找到（无候选）」且三种文案两两不同")
  void noCandidateTextIsDistinct(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("plain.txt");
    Files.writeString(file, "alpha\nbeta\ngamma\n");
    byte[] before = Files.readAllBytes(file);

    String firstLineMismatch =
        assertThrows(
                IllegalArgumentException.class,
                () -> tools.editFile(file.toString(), "alpha\nMISSING", "x"))
            .getMessage();
    String noCandidate =
        assertThrows(
                IllegalArgumentException.class,
                () -> tools.editFile(file.toString(), "zzz\nMISSING", "x"))
            .getMessage();

    Path dup = dir.resolve("dup.txt");
    Files.writeString(dup, "alpha\nalpha\n");
    String ambiguous =
        assertThrows(
                IllegalArgumentException.class, () -> tools.editFile(dup.toString(), "alpha", "x"))
            .getMessage();

    assertTrue(noCandidate.contains("原文本在文件中未找到（无候选）"), noCandidate);
    assertTrue(noCandidate.contains("先用 read_file 读取目标文件"), noCandidate);
    assertFalse(noCandidate.contains("候选行号"), "无候选时不能给出候选行号: " + noCandidate);

    assertFalse(firstLineMismatch.equals(noCandidate), "整段不符与无候选必须是两条不同文案");
    assertFalse(firstLineMismatch.contains("（无候选）"), firstLineMismatch);
    assertFalse(ambiguous.equals(firstLineMismatch), "多处匹配与整段不符必须是两条不同文案");
    assertFalse(ambiguous.equals(noCandidate), "多处匹配与无候选必须是两条不同文案");
    assertArrayEquals(before, Files.readAllBytes(file), "失败必须零写入");
  }

  @Test
  @DisplayName("US1 候选行号最多 5 个，超出时标注总数")
  void candidateLinesAreCapped(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("dups.txt");
    StringBuilder body = new StringBuilder();
    for (int i = 0; i < 8; i++) {
      body.append("dup\n");
    }
    Files.writeString(file, body.toString());

    String message =
        assertThrows(
                IllegalArgumentException.class,
                () -> tools.editFile(file.toString(), "dup\nMISSING", "x"))
            .getMessage();

    assertTrue(message.contains("候选行号: 1, 2, 3, 4, 5（共 8 处，仅列前 5 个）"), message);
  }

  @Test
  @DisplayName("US1 同一行内多处命中：提示扩大前后文无效，改换更长旧文本")
  void sameLineMultipleMatchesAskForLongerText(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("inline.txt");
    Files.writeString(file, "a foo b foo c\n");

    String message =
        assertThrows(
                IllegalArgumentException.class, () -> tools.editFile(file.toString(), "foo", "bar"))
            .getMessage();

    assertTrue(message.contains("匹配行号: 1, 1（共 2 处）"), message);
    assertTrue(message.contains("扩大前后文无效"), message);
  }

  @Test
  @DisplayName("US1 唯一性口径不放松：重叠出现（aaa 里的 aa）仍判为多处，零写入")
  void overlappingOccurrencesStayAmbiguous(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("overlap.txt");
    Files.writeString(file, "aaa\n");
    byte[] before = Files.readAllBytes(file);

    String message =
        assertThrows(
                IllegalArgumentException.class, () -> tools.editFile(file.toString(), "aa", "b"))
            .getMessage();

    assertTrue(message.contains("多处匹配"), message);
    assertTrue(message.contains("匹配行号: 1, 1（共 2 处）"), message);
    assertArrayEquals(before, Files.readAllBytes(file), "失败必须零写入");
  }

  @Test
  @DisplayName("US1 multi_edit 逐条失败复用同一套定位（含候选行号），文件逐字节不变")
  void multiEditReusesLocator(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("multi.txt");
    Files.writeString(file, "alpha\nbeta\ngamma\n");
    byte[] before = Files.readAllBytes(file);

    String missing =
        assertThrows(
                IllegalArgumentException.class,
                () ->
                    tools.multiEdit(
                        file.toString(),
                        List.of(
                            new FileTools.Edit("alpha", "ALPHA", false),
                            new FileTools.Edit("beta\nMISSING", "x", false))))
            .getMessage();
    assertTrue(missing.contains("第 2 个 edit 原文本在文件中未找到（整段不匹配）"), missing);
    assertTrue(missing.contains("候选行号: 2（共 1 处）"), missing);
    assertTrue(missing.contains("先用 read_file 回读"), missing);
    assertArrayEquals(before, Files.readAllBytes(file), "整批失败必须零写入");

    Path dup = dir.resolve("multi-dup.txt");
    Files.writeString(dup, "token\ntoken\n");
    String ambiguous =
        assertThrows(
                IllegalArgumentException.class,
                () ->
                    tools.multiEdit(
                        dup.toString(), List.of(new FileTools.Edit("token", "x", null))))
            .getMessage();
    assertTrue(ambiguous.contains("第 1 个 edit 原文本在文件中出现多次（多处匹配）"), ambiguous);
    assertTrue(ambiguous.contains("匹配行号: 1, 2（共 2 处）"), ambiguous);
    assertTrue(ambiguous.contains("扩大前后文"), ambiguous);
    assertEquals("token\ntoken\n", Files.readString(dup), "整批失败必须零写入");
  }

  // ---------- US2：成功回执报告修改位置 ----------

  @Test
  @DisplayName("US2 单行扩为多行：位置与行数和实际 diff 一致，且可据此回读")
  void singleLineExpandedToMultipleLines(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("expand.txt");
    Files.writeString(file, "line1\ntarget\nline3\n");

    String result = tools.editFile(file.toString(), "target", "a1\na2\na3");

    assertEquals(
        String.join(
            "\n",
            "已编辑: " + file,
            "位置: 第 2 行（替换前，1 起算）",
            "行数: 旧片段 1 行 → 新片段 3 行（+2 行）",
            "回读: read_file offset=2 limit=3（替换后内容所在范围）"),
        result);
    assertEquals("line1\na1\na2\na3\nline3\n", Files.readString(file), "实际写入必须与回执一致");
    assertTrue(
        tools
            .readFile(file.toString(), 2, 3)
            .startsWith(numbered(2, "a1") + "\n" + numbered(3, "a2") + "\n" + numbered(4, "a3")),
        "按回执的 offset / limit 必须能读回替换后内容");
  }

  @Test
  @DisplayName("US2 多行缩短：位置跨行，行数变化与实际 diff 一致，且可据此回读")
  void multiLineShortened(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("shrink.txt");
    Files.writeString(file, "line1\nblock-a\nblock-b\nblock-c\nline5\n");

    String result = tools.editFile(file.toString(), "block-a\nblock-b\nblock-c", "merged");

    assertEquals(
        String.join(
            "\n",
            "已编辑: " + file,
            "位置: 第 2-4 行（替换前，1 起算）",
            "行数: 旧片段 3 行 → 新片段 1 行（-2 行）",
            "回读: read_file offset=2 limit=1（替换后内容所在范围）"),
        result);
    assertEquals("line1\nmerged\nline5\n", Files.readString(file), "实际写入必须与回执一致");
    assertTrue(
        tools.readFile(file.toString(), 2, 1).startsWith(numbered(2, "merged")),
        "按回执的 offset / limit 必须能读回替换后内容");
  }

  @Test
  @DisplayName("US2 纯删除：新片段 0 行，回读指引指向删除位置之后的内容")
  void pureDeletionReportsZeroNewLines(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("delete.txt");
    Files.writeString(file, "keep\ndrop\nkeep2\n");

    String result = tools.editFile(file.toString(), "drop\n", "");

    assertEquals(
        String.join(
            "\n",
            "已编辑: " + file,
            "位置: 第 2 行（替换前，1 起算）",
            "行数: 旧片段 1 行 → 新片段 0 行（-1 行）",
            "回读: 该范围内容已删除，可用 read_file offset=2 查看后续内容"),
        result);
    assertEquals("keep\nkeep2\n", Files.readString(file));
    assertEquals(
        numbered(2, "keep2"),
        com.sableos.core.filechange.ReadFileVersionTag.strip(
            tools.readFile(file.toString(), 2, 1)));
  }

  @Test
  @DisplayName("US2 multi_edit 回执逐条给出位置与行数，全批成功才写入的语义不变")
  void multiEditReceiptReportsEachLocation(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("batch.txt");
    Files.writeString(file, "first\nsecond\nthird\n");

    String result =
        tools.multiEdit(
            file.toString(),
            List.of(
                new FileTools.Edit("second", "SECOND", false),
                new FileTools.Edit("third", "t1\nt2", false)));

    assertEquals(
        "已编辑 2 处: "
            + file
            + "\n第 1 个 edit 替换 1 次，位置 第 2 行，行数 1 → 1 行"
            + "\n第 2 个 edit 替换 1 次，位置 第 3 行，行数 1 → 2 行"
            + "\n位置按各 edit 应用前的文件内容计算（1 起算，可直接用于 read_file 回读）",
        result);
    assertEquals("first\nSECOND\nt1\nt2\n", Files.readString(file));
  }

  @Test
  @DisplayName("US2 multi_edit replaceAll 时逐处列出位置")
  void multiEditReplaceAllListsEachLocation(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("names.txt");
    Files.writeString(file, "foo\nbar\nfoo\n");

    String result =
        tools.multiEdit(file.toString(), List.of(new FileTools.Edit("foo", "baz", true)));

    assertEquals(
        "已编辑 1 处: "
            + file
            + "\n第 1 个 edit 替换 2 次（每处），位置 第 1 行、第 3 行，行数 1 → 1 行"
            + "\n位置按各 edit 应用前的文件内容计算（1 起算，可直接用于 read_file 回读）",
        result);
    assertEquals("baz\nbar\nbaz\n", Files.readString(file));
  }

  private static String numbered(int lineNumber, String text) {
    return String.format("%6d\t%s", lineNumber, text);
  }
}
