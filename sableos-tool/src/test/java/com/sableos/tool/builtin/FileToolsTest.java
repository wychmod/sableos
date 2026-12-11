package com.sableos.tool.builtin;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolResult;
import com.sableos.tool.ToolRegistry;
import com.sableos.tool.sandbox.ActionType;
import com.sableos.tool.sandbox.PermissiveSandbox;
import com.sableos.tool.sandbox.Sandbox;
import com.sableos.tool.sandbox.SandboxAction;
import com.sableos.tool.sandbox.SandboxViolationException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** FileTools 的回归测试：正常路径 + 白名单拦截 + 唯一编辑点 + grep/glob 上限与跳过语义。 */
class FileToolsTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  /** 与规格表一致的截断提示（未夹上限）。 */
  private static final String CONTINUATION = "…（共 %d 行，已显示 %d–%d；用 offset=%d 继续）";

  /** 单次返回上限，和实现里的缺省/上限一致。 */
  private static final int MAX_READ_LINES = 2000;

  /** 10 万行用例的返回体积上限，证明没有把整文件塞回上下文。 */
  private static final int MAX_RETURN_CHARS = 200 * 1024;

  private final FileTools tools = new FileTools(new PermissiveSandbox());

  @Test
  @DisplayName("read_file 默认带行号，读到末页不加截断提示")
  void readFile_returnsNumberedLinesWithoutTruncationNote(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("note.txt");
    Files.writeString(file, "你好，SableOS\nkey: value\na\tb\n");

    String result = bodyOnly(tools.readFile(file.toString(), null, null));

    assertEquals(
        numbered(1, "你好，SableOS") + "\n" + numbered(2, "key: value") + "\n" + numbered(3, "a\tb"),
        result);
    assertFalse(result.contains("…"), "末页不追加截断提示");
    assertFalse(result.contains("继续"));
  }

  @Test
  @DisplayName("044：read_file 结果尾部带路径 / 行范围 / 内容版本；正文剥离后与原来逐字节一致")
  void readFile_carriesVersionMetadata(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("calc.txt");
    Files.writeString(file, "return a + b\nsecond\n");

    String raw = tools.readFile(file.toString(), null, null);

    com.sableos.core.filechange.ReadFileVersionTag.Parsed parsed =
        com.sableos.core.filechange.ReadFileVersionTag.parse(raw).orElseThrow();
    assertEquals(
        numbered(1, "return a + b") + "\n" + numbered(2, "second"), parsed.strippedContent());
    assertEquals(file.toString(), parsed.record().path());
    assertEquals(1, parsed.record().startLine());
    assertEquals(2, parsed.record().endLine());
    assertEquals(
        com.sableos.core.filechange.FilePaths.sha256(
            com.sableos.core.filechange.FilePaths.resolveRealPath(file.toAbsolutePath())),
        parsed.record().sha256());
    assertEquals(Files.size(file), parsed.record().sizeBytes());
    assertNotNull(parsed.record().readAt());
    // 直接调用工具（无执行器上下文）时按调用绑定的标识为空
    assertNull(parsed.record().toolCallId());
  }

  @Test
  @DisplayName("044：执行器上下文里的 toolCallId 随结果带出（同一会话先后读同一文件可分别标记）")
  void readFile_recordsExecutorToolCallId(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("calc.txt");
    Files.writeString(file, "return a + b\n");

    String raw;
    com.sableos.core.tool.ToolInvocationContext.setToolCallId("call-xyz");
    try {
      raw = tools.readFile(file.toString(), null, null);
    } finally {
      com.sableos.core.tool.ToolInvocationContext.clear();
    }

    com.sableos.core.filechange.ReadFileVersionTag.Parsed parsed =
        com.sableos.core.filechange.ReadFileVersionTag.parse(raw).orElseThrow();
    assertEquals("call-xyz", parsed.record().toolCallId());
  }

  @Test
  @DisplayName("write_file 覆盖写入内容")
  void writeFile_writesContent(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("out.txt");

    String result = tools.writeFile(file.toString(), "written");

    assertEquals("已写入: " + file, result);
    assertEquals("written", Files.readString(file));
  }

  @Test
  @DisplayName("list_dir 按名称排序、换行连接")
  void listDir_listsSortedNames(@TempDir Path dir) throws IOException {
    Files.writeString(dir.resolve("c.txt"), "c");
    Files.writeString(dir.resolve("a.txt"), "a");
    Files.writeString(dir.resolve("b.txt"), "b");

    assertEquals("a.txt\nb.txt\nc.txt", tools.listDir(dir.toString()));
  }

  @Test
  @DisplayName("read_file 命中白名单外路径应被拦下（文件零接触）")
  void readFile_outsideWhitelistIsBlocked(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("secret.txt");
    Files.writeString(file, "top-secret");
    AtomicReference<SandboxAction> seen = new AtomicReference<>();
    Sandbox denying =
        action -> {
          seen.set(action);
          throw new SandboxViolationException("路径不在白名单");
        };
    FileTools guarded = new FileTools(denying);

    assertThrows(
        SandboxViolationException.class, () -> guarded.readFile(file.toString(), null, null));
    assertEquals(ActionType.FILE_READ, seen.get().type(), "校验动作应为 FILE_READ");
    assertEquals(file.toString(), seen.get().target());
    assertEquals("top-secret", Files.readString(file), "拦截后文件不得被碰");

    // 参数非法也不能绕过白名单：enforce 仍是第一动作，文件零接触。
    AtomicInteger denied = new AtomicInteger();
    Sandbox denyingFirst =
        action -> {
          denied.incrementAndGet();
          throw new SandboxViolationException("路径不在白名单");
        };
    assertThrows(
        SandboxViolationException.class,
        () -> new FileTools(denyingFirst).readFile(file.toString(), 0, null));
    assertEquals(1, denied.get());
    assertEquals("top-secret", Files.readString(file));
  }

  @Test
  @DisplayName("read_file 默认最多 2000 行，并带截断提示")
  void readFile_defaultsToTwoThousandLinesWithContinuation(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("long.txt");
    writeLines(file, MAX_READ_LINES + 1);

    String result = bodyOnly(tools.readFile(file.toString(), null, null));

    assertEquals(numbered(1, "line-1"), firstLine(result));
    assertTrue(result.contains(numbered(MAX_READ_LINES, "line-" + MAX_READ_LINES)));
    assertFalse(result.contains("line-" + (MAX_READ_LINES + 1)));
    assertTrue(result.endsWith(continuation(MAX_READ_LINES + 1, 1, MAX_READ_LINES)));
    assertFalse(result.contains("上限"), "缺省 limit 不是「请求超过上限」");
  }

  @Test
  @DisplayName("read_file 恰好 2000 行是末页，不加提示")
  void readFile_exactMaxLinesIsLastPage(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("exact.txt");
    writeLines(file, MAX_READ_LINES);

    String result = bodyOnly(tools.readFile(file.toString(), null, null));

    assertTrue(result.endsWith(numbered(MAX_READ_LINES, "line-" + MAX_READ_LINES)));
    assertFalse(result.contains("…"));
  }

  @Test
  @DisplayName("read_file 按 offset/limit 返回区间，未到末尾时提示下一偏移")
  void readFile_offsetAndLimitSelectWindow(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("window.txt");
    writeLines(file, 5);

    String result = bodyOnly(tools.readFile(file.toString(), 2, 2));

    assertEquals(
        numbered(2, "line-2") + "\n" + numbered(3, "line-3") + "\n" + continuation(5, 2, 3),
        result);
  }

  @Test
  @DisplayName("read_file 读到末页不追加截断提示")
  void readFile_lastPageOmitsTruncationNote(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("tail.txt");
    writeLines(file, 5);

    String result = bodyOnly(tools.readFile(file.toString(), 4, 10));

    assertEquals(numbered(4, "line-4") + "\n" + numbered(5, "line-5"), result);
    assertFalse(result.contains("…"));
    assertFalse(result.contains("继续"));
  }

  @Test
  @DisplayName("read_file 起始行超出总行数时说明总行数，不抛异常")
  void readFile_offsetBeyondEndNamesTotal(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("short.txt");
    writeLines(file, 5);

    assertEquals("（文件共 5 行，起始行 6 超出范围）", bodyOnly(tools.readFile(file.toString(), 6, null)));
  }

  @Test
  @DisplayName("read_file limit 超过 2000 时夹到上限，并在截断提示里说明")
  void readFile_limitAboveCapIsClampedAndNoted(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("clamp.txt");
    writeLines(file, MAX_READ_LINES + 500);

    String result = bodyOnly(tools.readFile(file.toString(), 1, MAX_READ_LINES + 3000));

    assertTrue(result.contains(numbered(1, "line-1")));
    assertTrue(result.contains(numbered(MAX_READ_LINES, "line-" + MAX_READ_LINES)));
    assertFalse(result.contains("line-" + (MAX_READ_LINES + 1)));
    assertTrue(
        result.endsWith(
            "…（共 "
                + (MAX_READ_LINES + 500)
                + " 行，已显示 1–"
                + MAX_READ_LINES
                + "；用 offset="
                + (MAX_READ_LINES + 1)
                + " 继续；上限 "
                + MAX_READ_LINES
                + "）"));
  }

  @Test
  @DisplayName("read_file 空文件返回占位文案")
  void readFile_emptyFileReturnsPlaceholder(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("empty.txt");
    Files.writeString(file, "");

    assertEquals("（空文件）", bodyOnly(tools.readFile(file.toString(), null, null)));
    assertEquals("（文件共 0 行，起始行 5 超出范围）", bodyOnly(tools.readFile(file.toString(), 5, 10)));
  }

  @Test
  @DisplayName("read_file 文件不存在或不是普通文件时点名路径")
  void readFile_missingOrNonRegularFileNamesPath(@TempDir Path dir) {
    Path missing = dir.resolve("missing.txt");

    IllegalArgumentException missingEx =
        assertThrows(
            IllegalArgumentException.class, () -> tools.readFile(missing.toString(), null, null));
    assertTrue(missingEx.getMessage().contains(missing.toString()));

    IllegalArgumentException dirEx =
        assertThrows(IllegalArgumentException.class, () -> tools.readFile(dir.toString(), 1, 10));
    assertTrue(dirEx.getMessage().contains(dir.toString()));
    assertTrue(dirEx.getMessage().contains("不是普通文件"));
  }

  @Test
  @DisplayName("read_file 非法 offset/limit 点名参数")
  void readFile_invalidOffsetOrLimitNamesParameter(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("note.txt");
    Files.writeString(file, "keep\n");

    IllegalArgumentException offsetEx =
        assertThrows(IllegalArgumentException.class, () -> tools.readFile(file.toString(), 0, 10));
    assertTrue(offsetEx.getMessage().contains("参数错误"));
    assertTrue(offsetEx.getMessage().contains("offset"));
    assertEquals("keep\n", Files.readString(file));

    IllegalArgumentException limitEx =
        assertThrows(IllegalArgumentException.class, () -> tools.readFile(file.toString(), 1, 0));
    assertTrue(limitEx.getMessage().contains("参数错误"));
    assertTrue(limitEx.getMessage().contains("limit"));

    IllegalArgumentException both =
        assertThrows(IllegalArgumentException.class, () -> tools.readFile(file.toString(), -1, -2));
    assertTrue(both.getMessage().contains("offset"));
    assertTrue(both.getMessage().contains("limit"));
  }

  @Test
  @DisplayName("read_file 十万行文件只回传窗口，返回字符数小于 200KB")
  void readFile_largeFileReturnStaysUnder200Kb(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("huge.txt");
    writeLines(file, 100_000);

    String result = bodyOnly(tools.readFile(file.toString(), null, null));

    assertTrue(result.length() < MAX_RETURN_CHARS, "实际长度 " + result.length());
    assertTrue(result.contains(numbered(1, "line-1")));
    assertTrue(result.contains(numbered(MAX_READ_LINES, "line-" + MAX_READ_LINES)));
    assertFalse(result.contains("line-2001"));
    assertFalse(result.contains("line-100000"));
    assertTrue(result.endsWith(continuation(100_000, 1, MAX_READ_LINES)));
  }

  @Test
  @DisplayName("read_file 的 offset/limit 是可选参数，只传 path 仍能读")
  void readFile_offsetAndLimitAreOptionalInSchema(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("schema.txt");
    writeLines(file, 3);
    ToolRegistry registry = new ToolRegistry();
    registry.registerAnnotated(new FileTools(new PermissiveSandbox()));
    SableTool readFile = registry.find("read_file");

    assertEquals("读取文本文件的指定行范围，返回带行号的内容", readFile.getDescription());
    JsonNode schema = MAPPER.readTree(readFile.getInputSchema());
    assertTrue(schema.get("properties").has("path"));
    assertTrue(schema.get("properties").has("offset"));
    assertTrue(schema.get("properties").has("limit"));
    String required = schema.get("required").toString();
    assertTrue(required.contains("path"));
    assertFalse(required.contains("offset"));
    assertFalse(required.contains("limit"));

    String path = file.toString().replace("\\", "\\\\").replace("\"", "\\\"");
    ToolResult defaults = readFile.execute(MAPPER.readTree("{\"path\":\"" + path + "\"}"));
    assertTrue(defaults.success());
    assertTrue(defaults.content().contains("line-1"));
    assertTrue(defaults.content().contains("line-3"));

    ToolResult window =
        readFile.execute(MAPPER.readTree("{\"path\":\"" + path + "\",\"offset\":2,\"limit\":1}"));
    assertTrue(window.success());
    assertTrue(window.content().contains("line-2"));
    assertFalse(window.content().contains("line-1"));
    assertFalse(window.content().contains("line-3"));
  }

  @Test
  @DisplayName("edit_file 唯一匹配点被替换")
  void editFile_replacesUniqueOccurrence(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("app.yaml");
    Files.writeString(file, "name: old\nport: 8080\n");

    String result = tools.editFile(file.toString(), "old", "new");

    assertEquals(
        String.join(
            "\n",
            "已编辑: " + file,
            "位置: 第 1 行（替换前，1 起算）",
            "行数: 旧片段 1 行 → 新片段 1 行（行数不变）",
            "回读: read_file offset=1 limit=1（替换后内容所在范围）"),
        result);
    assertEquals("name: new\nport: 8080\n", Files.readString(file));
  }

  @Test
  @DisplayName("edit_file 原文本未找到_报错且文件零字节改动")
  void editFile_oldStringNotFoundFailsWithoutWriting(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("app.yaml");
    Files.writeString(file, "name: old\n");

    assertThrows(
        IllegalArgumentException.class, () -> tools.editFile(file.toString(), "missing", "new"));

    assertEquals("name: old\n", Files.readString(file));
  }

  @Test
  @DisplayName("edit_file 原文本多处出现_报错且文件零字节改动")
  void editFile_multipleOccurrencesFailWithoutWriting(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("app.yaml");
    Files.writeString(file, "key: v\nkey: v\n");

    assertThrows(
        IllegalArgumentException.class, () -> tools.editFile(file.toString(), "key: v", "key: w"));

    assertEquals("key: v\nkey: v\n", Files.readString(file));
  }

  @Test
  @DisplayName("multi_edit 三处替换全部生效，并带回每条的替换次数")
  void multiEdit_appliesThreeEdits(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("A.java");
    Files.writeString(file, "int x = 1;\nint y = 2;\nint z = 3;\n");

    String result =
        tools.multiEdit(
            file.toString(),
            List.of(
                new FileTools.Edit("int x = 1", "int x = 10", false),
                new FileTools.Edit("int y = 2", "int y = 20", false),
                new FileTools.Edit("int z = 3", "int z = 30", null)));

    assertEquals("int x = 10;\nint y = 20;\nint z = 30;\n", Files.readString(file));
    assertTrue(result.startsWith("已编辑 3 处: " + file));
    assertTrue(result.contains("第 1 个 edit 替换 1 次"));
    assertTrue(result.contains("第 2 个 edit 替换 1 次"));
    assertTrue(result.contains("第 3 个 edit 替换 1 次"));
  }

  @Test
  @DisplayName("multi_edit 第 2 个 edit 失败时文件一个字节都不变")
  void multiEdit_secondEditFailsLeavesFileBytesUntouched(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("a.java");
    String original = "class A { int x = 1; }";
    Files.writeString(file, original);
    byte[] before = Files.readAllBytes(file);

    // 规格 7.3：第一条在内存里会成功，第二条必失败；失败结果由执行器收成 ToolResult，文件零写入。
    IllegalArgumentException ex =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                tools.multiEdit(
                    file.toString(),
                    List.of(
                        new FileTools.Edit("int x = 1", "int x = 2", false),
                        new FileTools.Edit("不存在的文本", "y", false))));

    assertTrue(ex.getMessage().contains("第 2 个"));
    assertTrue(ex.getMessage().contains("未找到"));
    assertArrayEquals(before, Files.readAllBytes(file));
    assertEquals(original, Files.readString(file));
  }

  @Test
  @DisplayName("multi_edit 后一条编辑看到前一条改完的文本")
  void multiEdit_laterEditSeesEarlierInsertion(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("A.java");
    Files.writeString(file, "class A { }");

    String result =
        tools.multiEdit(
            file.toString(),
            List.of(
                new FileTools.Edit("class A { }", "class A { int x = 1; }", false),
                new FileTools.Edit("int x = 1", "int x = 2", false)));

    assertEquals("class A { int x = 2; }", Files.readString(file));
    assertTrue(result.contains("已编辑 2 处: " + file));
    assertTrue(result.contains("第 1 个 edit 替换 1 次"));
    assertTrue(result.contains("第 2 个 edit 替换 1 次"));
  }

  @Test
  @DisplayName("multi_edit replaceAll 替换全部并返回次数")
  void multiEdit_replaceAllCountsOccurrences(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("names.txt");
    Files.writeString(file, "foo foo foo");

    String result =
        tools.multiEdit(file.toString(), List.of(new FileTools.Edit("foo", "bar", true)));

    assertEquals("bar bar bar", Files.readString(file));
    assertTrue(result.startsWith("已编辑 1 处: " + file));
    assertTrue(result.contains("第 1 个 edit 替换 3 次"));
  }

  @Test
  @DisplayName("multi_edit 多处匹配且未开 replaceAll 时报错且文件不变")
  void multiEdit_multipleMatchesWithoutReplaceAllFails(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("dup.txt");
    Files.writeString(file, "keep\nbar bar\n");
    byte[] before = Files.readAllBytes(file);

    IllegalArgumentException disabled =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                tools.multiEdit(
                    file.toString(),
                    List.of(
                        new FileTools.Edit("keep", "kept", false),
                        new FileTools.Edit("bar", "baz", false))));
    assertTrue(disabled.getMessage().contains("第 2 个"));
    assertTrue(disabled.getMessage().contains("多处匹配"));
    assertTrue(disabled.getMessage().contains("匹配行号: 2, 2（共 2 处）"));
    assertTrue(disabled.getMessage().contains("扩大前后文无效"), "同一行内多处命中，扩大前后文没有意义，必须改换更长的旧文本");
    assertArrayEquals(before, Files.readAllBytes(file));

    IllegalArgumentException defaulted =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                tools.multiEdit(file.toString(), List.of(new FileTools.Edit("bar", "baz", null))));
    assertTrue(defaulted.getMessage().contains("第 1 个"));
    assertTrue(defaulted.getMessage().contains("多处匹配"));
    assertArrayEquals(before, Files.readAllBytes(file));
  }

  @Test
  @DisplayName("multi_edit 空 oldString 点名第几个 edit，且不写文件")
  void multiEdit_emptyOldStringNamesEdit(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("a.txt");
    Files.writeString(file, "keep");
    byte[] before = Files.readAllBytes(file);

    IllegalArgumentException ex =
        assertThrows(
            IllegalArgumentException.class,
            () -> tools.multiEdit(file.toString(), List.of(new FileTools.Edit("", "x", false))));

    assertTrue(ex.getMessage().contains("第 1 个"));
    assertTrue(ex.getMessage().contains("空 oldString"));
    assertArrayEquals(before, Files.readAllBytes(file));
  }

  @Test
  @DisplayName("multi_edit 空列表或超过 50 条直接拒绝，文件不变")
  void multiEdit_rejectsEmptyOrOversizedBatch(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("a.txt");
    Files.writeString(file, "keep");
    byte[] before = Files.readAllBytes(file);

    IllegalArgumentException empty =
        assertThrows(
            IllegalArgumentException.class, () -> tools.multiEdit(file.toString(), List.of()));
    assertTrue(empty.getMessage().contains("为空"));
    assertArrayEquals(before, Files.readAllBytes(file));

    IllegalArgumentException missing =
        assertThrows(IllegalArgumentException.class, () -> tools.multiEdit(file.toString(), null));
    assertTrue(missing.getMessage().contains("为空"));
    assertArrayEquals(before, Files.readAllBytes(file));

    List<FileTools.Edit> tooMany = new ArrayList<>();
    for (int i = 0; i < 51; i++) {
      tooMany.add(new FileTools.Edit("keep", "kept", false));
    }
    IllegalArgumentException over =
        assertThrows(
            IllegalArgumentException.class, () -> tools.multiEdit(file.toString(), tooMany));
    assertTrue(over.getMessage().contains("50"));
    assertTrue(over.getMessage().contains("51"));
    assertArrayEquals(before, Files.readAllBytes(file));
  }

  @Test
  @DisplayName("multi_edit 恰好 50 条全部生效")
  void multiEdit_acceptsFiftyEdits(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("batch.txt");
    StringBuilder original = new StringBuilder();
    List<FileTools.Edit> edits = new ArrayList<>();
    for (int i = 0; i < 50; i++) {
      String token = String.format("k%02d", i);
      original.append(token).append('\n');
      edits.add(new FileTools.Edit(token, String.format("v%02d", i), false));
    }
    Files.writeString(file, original.toString());

    String result = tools.multiEdit(file.toString(), edits);

    assertTrue(result.startsWith("已编辑 50 处: " + file));
    assertTrue(result.contains("第 50 个 edit 替换 1 次"));
    String written = Files.readString(file);
    assertTrue(written.contains("v00"));
    assertTrue(written.contains("v49"));
    assertFalse(written.contains("k00"));
    assertFalse(written.contains("k49"));
  }

  @Test
  @DisplayName("multi_edit 白名单没过时不读不写，参数非法也不能绕过")
  void multiEdit_sandboxIsFirstExternalAction(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("secret.txt");
    Files.writeString(file, "top-secret");
    byte[] before = Files.readAllBytes(file);
    AtomicReference<SandboxAction> seen = new AtomicReference<>();
    Sandbox denying =
        action -> {
          seen.set(action);
          throw new SandboxViolationException("路径不在白名单");
        };

    assertThrows(
        SandboxViolationException.class,
        () ->
            new FileTools(denying)
                .multiEdit(
                    file.toString(), List.of(new FileTools.Edit("top-secret", "nope", false))));
    assertEquals(ActionType.FILE_WRITE, seen.get().type());
    assertEquals(file.toString(), seen.get().target());
    assertArrayEquals(before, Files.readAllBytes(file));

    AtomicInteger denied = new AtomicInteger();
    Sandbox denyingFirst =
        action -> {
          denied.incrementAndGet();
          throw new SandboxViolationException("路径不在白名单");
        };
    assertThrows(
        SandboxViolationException.class,
        () -> new FileTools(denyingFirst).multiEdit(file.toString(), List.of()));
    assertEquals(1, denied.get(), "空列表也得先过白名单，不能先返回参数错误");
    assertArrayEquals(before, Files.readAllBytes(file));
  }

  @Test
  @DisplayName("multi_edit 经注解管道注册后，schema 可调用且失败消息含第 N 个")
  void multiEdit_registersAndRoundTripsThroughToolCallback(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("pipe.txt");
    Files.writeString(file, "alpha beta");
    ToolRegistry registry = new ToolRegistry();
    registry.registerAnnotated(new FileTools(new PermissiveSandbox()));
    SableTool multiEdit = registry.find("multi_edit");

    // 037 US1：描述已改写为场景化表述，这里只钉住「多处精确替换 + 一次提交」语义未被改回模糊说法。
    assertTrue(multiEdit.getDescription().contains("多处精确替换"));
    assertTrue(multiEdit.getDescription().contains("一次提交"));
    JsonNode schema = MAPPER.readTree(multiEdit.getInputSchema());
    assertTrue(schema.get("properties").has("path"));
    assertTrue(schema.get("properties").has("edits"));
    String required = schema.get("required").toString();
    assertTrue(required.contains("path"));
    assertTrue(required.contains("edits"));

    String path = file.toString().replace("\\", "\\\\").replace("\"", "\\\"");
    ToolResult ok =
        multiEdit.execute(
            MAPPER.readTree(
                "{\"path\":\""
                    + path
                    + "\",\"edits\":[{\"oldString\":\"alpha\",\"newString\":\"ALPHA\"},"
                    + "{\"oldString\":\"beta\",\"newString\":\"BETA\",\"replaceAll\":false}]}"));
    assertTrue(ok.success());
    assertTrue(ok.content().contains("已编辑 2 处: "));
    assertTrue(ok.content().contains("第 1 个 edit 替换 1 次"));
    assertEquals("ALPHA BETA", Files.readString(file));

    byte[] before = Files.readAllBytes(file);
    RuntimeException failed =
        assertThrows(
            RuntimeException.class,
            () ->
                multiEdit.execute(
                    MAPPER.readTree(
                        "{\"path\":\""
                            + path
                            + "\",\"edits\":[{\"oldString\":\"ALPHA\",\"newString\":\"A\"},"
                            + "{\"oldString\":\"不存在\",\"newString\":\"x\"}]}")));
    assertTrue(failed.getMessage().contains("第 2 个"));
    assertTrue(failed.getMessage().contains("未找到"));
    assertArrayEquals(before, Files.readAllBytes(file));
  }

  @Test
  @DisplayName("grep 命中返回 文件:行号:内容")
  void grep_returnsPathLineContent(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("config.yaml");
    Files.writeString(file, "alpha\nneedle here\nomega\n");

    String result = tools.grep("needle", dir.toString());

    assertEquals(file + ":2:needle here", result);
  }

  @Test
  @DisplayName("grep 超过 200 条_截断并标注")
  void grep_truncatesAtTwoHundredWithNote(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("big.log");
    Files.writeString(
        file, IntStream.range(0, 250).mapToObj(i -> "hit " + i + "\n").reduce("", String::concat));

    String result = tools.grep("hit", dir.toString());

    assertTrue(result.contains("已达 200 条上限"));
    assertEquals(201, result.split("\n").length, "200 条命中 + 1 条截断标注");
  }

  @Test
  @DisplayName("grep 二进制/非 UTF-8 文件跳过不中断")
  void grep_skipsBinaryAndNonUtf8Files(@TempDir Path dir) throws IOException {
    Path good = dir.resolve("good.txt");
    Files.writeString(good, "needle\n");
    Path binary = dir.resolve("binary.bin");
    byte[] invalidUtf8 =
        new byte[] {'n', 'e', 'e', 'd', 'l', 'e', '\n', (byte) 0xC3, 0x28, (byte) 0xFF};
    Files.write(binary, invalidUtf8);

    String result = tools.grep("needle", dir.toString());

    assertTrue(result.contains(good.toString()), "正常文件仍被搜到");
    assertFalse(result.contains(binary.toString()), "二进制文件应被跳过");
  }

  @Test
  @DisplayName("glob 递归模式命中多层文件（含根下单段补匹配）")
  void glob_matchesRecursivePattern(@TempDir Path dir) throws IOException {
    Path top = dir.resolve("top.txt");
    Files.writeString(top, "top");
    Path nested = dir.resolve("sub").resolve("inner.txt");
    Files.createDirectories(nested.getParent());
    Files.writeString(nested, "inner");
    Files.writeString(dir.resolve("skip.md"), "skip");

    String result = tools.glob("**/*.txt", dir.toString());

    assertTrue(result.contains(top.toString()), "根下单段文件需补匹配");
    assertTrue(result.contains(nested.toString()));
    assertFalse(result.contains("skip.md"));
  }

  @Test
  @DisplayName("glob 超过 200 条_截断并标注")
  void glob_truncatesAtTwoHundredWithNote(@TempDir Path dir) throws IOException {
    for (int i = 0; i < 250; i++) {
      Files.writeString(dir.resolve("f" + i + ".txt"), "x");
    }

    String result = tools.glob("*.txt", dir.toString());

    assertTrue(result.contains("已达 200 条上限"));
    assertEquals(201, result.split("\n").length, "200 条命中 + 1 条截断标注");
  }

  @Test
  @DisplayName("grep 无命中_返回占位文案")
  void grep_noMatchReturnsPlaceholder(@TempDir Path dir) throws IOException {
    Files.writeString(dir.resolve("a.txt"), "aaa");

    assertEquals("（无匹配）", tools.grep("zzz", dir.toString()));
  }

  // ---------- 037 US3：grep 逐行读取 ----------

  @Test
  @DisplayName("grep 大文件逐行读取：100 万行只回传命中，不整文件载入")
  void grep_largeFileStreamsInsteadOfLoadingWholeFile(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("huge.log");
    // 约 10 MiB、100 万行；只有第 999_999 行命中
    try (java.io.BufferedWriter writer = Files.newBufferedWriter(file)) {
      for (int i = 1; i <= 1_000_000; i++) {
        writer.write(i == 999_999 ? "needle at the end" : "line-" + i);
        writer.newLine();
      }
    }

    String result = tools.grep("needle", dir.toString());

    assertEquals(file + ":999999:needle at the end", result);
  }

  @Test
  @DisplayName("grep 恰好 200 条不提示截断，第 201 条才提示")
  void grep_exactlyTwoHundredHasNoTruncationNote(@TempDir Path dir) throws IOException {
    Path exact = dir.resolve("exact.log");
    Files.writeString(
        exact,
        IntStream.rangeClosed(1, 200).mapToObj(i -> "hit " + i + "\n").reduce("", String::concat));

    String result = tools.grep("hit", dir.toString());

    assertEquals(200, result.split("\n").length, "恰好 200 条命中，不加截断标注");
    assertFalse(result.contains("已达 200 条上限"));

    Path overflow = dir.resolve("overflow.log");
    Files.writeString(overflow, "hit 201\n");

    String truncated = tools.grep("hit", dir.toString());

    assertTrue(truncated.contains("已达 200 条上限"), "第 201 条有效命中后才出现截断标注");
    assertEquals(201, truncated.split("\n").length, "200 条命中 + 1 条截断标注");
  }

  @Test
  @DisplayName("grep 单文件前段命中、后段非法 UTF-8：丢弃该文件全部命中，其它文件照常")
  void grep_discardsWholeFileWhenDecodingFailsMidway(@TempDir Path dir) throws IOException {
    Path broken = dir.resolve("a-broken.log");
    java.io.ByteArrayOutputStream raw = new java.io.ByteArrayOutputStream();
    raw.writeBytes(
        "needle first\nneedle second\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    // 非法 UTF-8 继续字节：解码器读到这一行时才会失败
    raw.write(new byte[] {(byte) 0xC3, 0x28, (byte) 0xFF, '\n'});
    Files.write(broken, raw.toByteArray());

    Path good = dir.resolve("z-good.log");
    Files.writeString(good, "needle good\n");

    String result = tools.grep("needle", dir.toString());

    assertFalse(result.contains(broken.toString()), "解码失败的文件不能返回已收集的半截命中");
    assertTrue(result.contains(good.toString() + ":1:needle good"), "其它文件的结果不受影响");
    assertEquals(1, result.split("\n").length, "只剩正常文件那一条");
  }

  // ---------- 037 US4：目录排除 ----------

  @Test
  @DisplayName("空排除配置：grep / glob 输出与未配置时逐字节一致")
  void emptyExclusions_leaveSearchOutputUntouched(@TempDir Path dir) throws IOException {
    Path nested = dir.resolve("sub").resolve("inner.txt");
    Files.createDirectories(nested.getParent());
    Files.writeString(nested, "needle\n");
    Files.writeString(dir.resolve("top.txt"), "needle\n");

    FileTools plain = new FileTools(new PermissiveSandbox());
    FileTools explicitEmpty =
        new FileTools(new PermissiveSandbox(), SearchExclusions.of(List.of()));

    assertEquals(
        plain.grep("needle", dir.toString()), explicitEmpty.grep("needle", dir.toString()));
    assertEquals(
        plain.glob("**/*.txt", dir.toString()), explicitEmpty.glob("**/*.txt", dir.toString()));
    assertFalse(plain.grep("needle", dir.toString()).contains("排除"));
  }

  @Test
  @DisplayName("显式排除：grep 与 glob 一致跳过 node_modules，未排除目录照常命中")
  void exclusions_skipSameSubtreesForGrepAndGlob(@TempDir Path dir) throws IOException {
    Path excluded = dir.resolve("node_modules").resolve("dep");
    Files.createDirectories(excluded);
    Files.writeString(excluded.resolve("index.js"), "needle\n");
    Path kept = dir.resolve("src");
    Files.createDirectories(kept);
    Files.writeString(kept.resolve("app.js"), "needle\n");

    FileTools filtered =
        new FileTools(new PermissiveSandbox(), SearchExclusions.of(List.of("node_modules")));

    String grepResult = filtered.grep("needle", dir.toString());
    assertTrue(grepResult.contains(kept.resolve("app.js").toString()), "未排除目录照常命中");
    assertFalse(grepResult.contains("index.js"), "被排除子树不得出现命中");
    assertTrue(grepResult.contains("已按 sableos.tools.search.exclude 排除目录: node_modules"));

    String globResult = filtered.glob("**/*.js", dir.toString());
    assertTrue(globResult.contains(kept.resolve("app.js").toString()));
    assertFalse(globResult.contains("index.js"));
    assertTrue(globResult.contains("已按 sableos.tools.search.exclude 排除目录: node_modules"));

    // 空配置对照：同一目录树不排除时两个工具都能搜到
    assertTrue(tools.grep("needle", dir.toString()).contains("index.js"));
    assertTrue(tools.glob("**/*.js", dir.toString()).contains("index.js"));
  }

  @Test
  @DisplayName("仅排除子树里有匹配：给出「无匹配」并附本次排除说明")
  void exclusions_onlyExcludedSubtreeMatchesExplainsWhy(@TempDir Path dir) throws IOException {
    Path excluded = dir.resolve("target").resolve("classes");
    Files.createDirectories(excluded);
    Files.writeString(excluded.resolve("App.class"), "needle\n");
    Files.writeString(dir.resolve("notes.md"), "nothing here\n");

    FileTools filtered =
        new FileTools(new PermissiveSandbox(), SearchExclusions.of(List.of("target")));

    String grepResult = filtered.grep("needle", dir.toString());
    assertTrue(grepResult.startsWith("（无匹配）"), grepResult);
    assertTrue(grepResult.contains("排除目录: target"), "必须说明是排除规则导致的空结果");

    String globResult = filtered.glob("**/*.class", dir.toString());
    assertTrue(globResult.startsWith("（无匹配）"), globResult);
    assertTrue(globResult.contains("排除目录: target"));
  }

  @Test
  @DisplayName("多级相对路径段规则只命中完整尾部序列，同名上级目录不受影响")
  void exclusions_matchTrailingRelativeSegmentsOnly(@TempDir Path dir) throws IOException {
    Path generated = dir.resolve("build").resolve("generated").resolve("deep").resolve("Gen.java");
    Files.createDirectories(generated.getParent());
    Files.writeString(generated, "needle\n");
    Path otherBuild = dir.resolve("build").resolve("src").resolve("Kept.java");
    Files.createDirectories(otherBuild.getParent());
    Files.writeString(otherBuild, "needle\n");

    FileTools filtered =
        new FileTools(new PermissiveSandbox(), SearchExclusions.of(List.of("build/generated")));

    String result = filtered.grep("needle", dir.toString());

    assertFalse(result.contains("Gen.java"), "build/generated 子树整体跳过");
    assertTrue(result.contains("Kept.java"), "build/src 不受影响");
  }

  @Test
  @DisplayName("直接点名文件 grep 时不受目录排除影响")
  void exclusions_doNotApplyToExplicitSingleFile(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("node_modules").resolve("kept.txt");
    Files.createDirectories(file.getParent());
    Files.writeString(file, "needle\n");

    FileTools filtered =
        new FileTools(new PermissiveSandbox(), SearchExclusions.of(List.of("node_modules")));

    assertEquals(file + ":1:needle", filtered.grep("needle", file.toString()));
  }

  @Test
  @DisplayName("write_file 父目录缺失_失败点名路径（不自动建目录）")
  void writeFile_missingParentFailsLoud(@TempDir Path dir) {
    Path target = dir.resolve("no-such-dir").resolve("out.txt");

    assertThrows(RuntimeException.class, () -> tools.writeFile(target.toString(), "x"));
    assertFalse(Files.exists(target));
  }

  private static void writeLines(Path file, int count) throws IOException {
    StringBuilder body = new StringBuilder();
    for (int i = 1; i <= count; i++) {
      body.append("line-").append(i).append('\n');
    }
    Files.writeString(file, body.toString());
  }

  /** 044：read_file 结果尾部带有版本元信息；断言正文时先剥离（元信息本身由专项用例覆盖）。 */
  private static String bodyOnly(String result) {
    return com.sableos.core.filechange.ReadFileVersionTag.strip(result);
  }

  private static String numbered(int lineNumber, String text) {
    return String.format("%6d\t%s", lineNumber, text);
  }

  private static String continuation(int total, int from, int to) {
    return String.format(CONTINUATION, total, from, to, to + 1);
  }

  private static String firstLine(String text) {
    int newline = text.indexOf('\n');
    return newline < 0 ? text : text.substring(0, newline);
  }
}
