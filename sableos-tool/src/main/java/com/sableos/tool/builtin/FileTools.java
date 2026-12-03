package com.sableos.tool.builtin;

import com.sableos.core.tool.SideEffectClass;
import com.sableos.core.tool.ToolAttributes;
import com.sableos.tool.sandbox.ActionType;
import com.sableos.tool.sandbox.Sandbox;
import com.sableos.tool.sandbox.SandboxAction;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * 内置文件工具（read_file / write_file / list_dir / edit_file / multi_edit / grep / glob）。
 *
 * <p>硬规矩：每个方法第一行过 {@code sandbox.enforce} 路径白名单——校验不过异常拦下，文件根本不碰（契约 S1）。
 */
public class FileTools {

  /** grep / glob 单次返回上限，防超大目录撑爆上下文。 */
  private static final int MAX_MATCHES = 200;

  /** read_file 缺省起始行（1 起算）。 */
  private static final int DEFAULT_READ_OFFSET = 1;

  /** read_file 单次最多返回的行数，也是缺省 limit。 */
  private static final int MAX_READ_LINES = 2000;

  /** multi_edit 一次调用允许的编辑条数。空列表或超过此数直接拒绝，避免一次塞爆审计。 */
  private static final int MAX_EDITS = 50;

  /** 行号右对齐宽度：{@code %6d}。 */
  private static final int LINE_NUMBER_WIDTH = 6;

  /** 截断标注：到限且仍有命中时追加。 */
  private static final String TRUNCATION_NOTE = "...（已达 " + MAX_MATCHES + " 条上限，结果截断）";

  /** glob 递归前缀；Java PathMatcher 对根下单段相对路径需去掉后再补匹配。 */
  private static final String GLOB_RECURSIVE_PREFIX = "**/";

  private final Sandbox sandbox;

  public FileTools(Sandbox sandbox) {
    this.sandbox = sandbox;
  }

  @Tool(name = "read_file", description = "读取文本文件的指定行范围，返回带行号的内容")
  @ToolAttributes(
      readOnly = true,
      parallelizable = true,
      sideEffectClass = SideEffectClass.READ_ONLY)
  public String readFile(
      @ToolParam(description = "文件路径") String path,
      @ToolParam(required = false, description = "起始行号，从 1 开始，默认 1") Integer offset,
      @ToolParam(required = false, description = "最多读取行数，默认 2000，上限 2000") Integer limit) {
    sandbox.enforce(new SandboxAction(ActionType.FILE_READ, path));
    int start = offset == null ? DEFAULT_READ_OFFSET : offset;
    rejectInvalidRange(start, limit);
    boolean limitClamped = limit != null && limit > MAX_READ_LINES;
    int maxLines = limit == null ? MAX_READ_LINES : Math.min(limit, MAX_READ_LINES);
    Path file = Path.of(path);
    if (!Files.isRegularFile(file)) {
      throw new IllegalArgumentException("文件不存在或不是普通文件: " + path);
    }
    ReadWindow window = readWindow(file, path, start, maxLines);
    if (window.lines().isEmpty()) {
      // 空文件优先于「起始行超出范围」：默认从第 1 行读一个 0 行文件，应告诉模型它是空的。
      if (start == DEFAULT_READ_OFFSET) {
        return "（空文件）";
      }
      return outOfRange(window.total(), start);
    }
    int end = start + window.lines().size() - 1;
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < window.lines().size(); i++) {
      if (out.length() > 0) {
        out.append('\n');
      }
      out.append(formatLine(start + i, window.lines().get(i)));
    }
    // 读到末页不追加截断提示；limit 超过上限时，把「上限 2000」写进截断提示。
    if (window.truncated()) {
      out.append('\n');
      out.append(truncationNote(window.total(), start, end, limitClamped));
    }
    return out.toString();
  }

  /** offset 或 limit 小于 1：抛出点名参数的 {@link IllegalArgumentException}。执行器把它收成失败结果，模型看不到裸栈。 */
  private static void rejectInvalidRange(int start, Integer limit) {
    boolean badOffset = start < DEFAULT_READ_OFFSET;
    boolean badLimit = limit != null && limit < 1;
    if (badOffset && badLimit) {
      throw new IllegalArgumentException(
          "参数错误：offset 必须从 1 开始（实际为 " + start + "），limit 必须大于等于 1（实际为 " + limit + "）");
    }
    if (badOffset) {
      throw new IllegalArgumentException("参数错误：offset 必须从 1 开始，实际为 " + start);
    }
    if (badLimit) {
      throw new IllegalArgumentException("参数错误：limit 必须大于等于 1，实际为 " + limit);
    }
  }

  /**
   * 流式读取窗口：只把 {@code [start, start+maxLines)} 的内容留在内存里，其余行只计数、不保留， 避免对大文件调用 {@code readAllLines} 直接
   * OOM。
   */
  private static ReadWindow readWindow(Path file, String path, int start, int maxLines) {
    List<String> window = new ArrayList<>(Math.min(maxLines, 256));
    int total = 0;
    try (BufferedReader reader = Files.newBufferedReader(file)) {
      String line;
      while ((line = reader.readLine()) != null) {
        total++;
        if (total >= start && window.size() < maxLines) {
          window.add(line);
        }
      }
    } catch (IOException e) {
      throw new UncheckedIOException("读取文件失败: " + path, e);
    }
    boolean truncated = window.size() == maxLines && total > start + maxLines - 1;
    return new ReadWindow(List.copyOf(window), total, truncated);
  }

  /** 行号右对齐 6 位 + TAB + 原文。分隔用 TAB，避免正文里的冒号和 grep 的 {@code 文件:行号:内容} 撞车。 */
  private static String formatLine(int lineNumber, String text) {
    return String.format("%" + LINE_NUMBER_WIDTH + "d\t%s", lineNumber, text);
  }

  /** 未读到末尾时的截断提示。{@code limitClamped} 时在同一句里说明上限。 */
  private static String truncationNote(int total, int from, int to, boolean limitClamped) {
    StringBuilder note = new StringBuilder();
    note.append("\u2026（共 ")
        .append(total)
        .append(" 行，已显示 ")
        .append(from)
        .append('\u2013')
        .append(to)
        .append("；用 offset=")
        .append(to + 1)
        .append(" 继续");
    if (limitClamped) {
      note.append("；上限 ").append(MAX_READ_LINES);
    }
    note.append('）');
    return note.toString();
  }

  private static String outOfRange(int total, int start) {
    return "（文件共 " + total + " 行，起始行 " + start + " 超出范围）";
  }

  @Tool(name = "write_file", description = "把内容写入指定路径的文件（覆盖写）")
  @ToolAttributes(sideEffectClass = SideEffectClass.WRITE)
  public String writeFile(
      @ToolParam(description = "要写入的文件路径") String path,
      @ToolParam(description = "要写入的内容") String content) {
    sandbox.enforce(new SandboxAction(ActionType.FILE_WRITE, path));
    try {
      // 不自动建父目录（spec 边界）：父目录缺失即失败点名，由模型显式决定目录结构
      Files.writeString(Path.of(path), content);
      return "已写入: " + path;
    } catch (IOException e) {
      throw new UncheckedIOException("写入文件失败: " + path, e);
    }
  }

  @Tool(name = "list_dir", description = "列出指定目录下的文件和子目录名")
  @ToolAttributes(
      readOnly = true,
      parallelizable = true,
      sideEffectClass = SideEffectClass.READ_ONLY)
  public String listDir(@ToolParam(description = "要列出的目录路径") String path) {
    sandbox.enforce(new SandboxAction(ActionType.FILE_READ, path));
    Path dir = Path.of(path);
    if (!Files.isDirectory(dir)) {
      throw new IllegalArgumentException("目录不存在: " + path);
    }
    try (Stream<Path> entries = Files.list(dir)) {
      return entries
          .map(p -> String.valueOf(p.getFileName()))
          .sorted()
          .collect(Collectors.joining("\n"));
    } catch (IOException e) {
      throw new UncheckedIOException("列目录失败: " + path, e);
    }
  }

  @Tool(name = "edit_file", description = "把文件中一段唯一出现的旧文本替换为新文本（局部编辑，不整文件覆盖）")
  @ToolAttributes(sideEffectClass = SideEffectClass.WRITE)
  public String editFile(
      @ToolParam(description = "要编辑的文件路径") String path,
      @ToolParam(description = "要被替换的原文本（必须在文件中唯一出现）") String oldString,
      @ToolParam(description = "替换后的新文本") String newString) {
    sandbox.enforce(new SandboxAction(ActionType.FILE_WRITE, path));
    Path file = Path.of(path);
    if (!Files.isRegularFile(file)) {
      throw new IllegalArgumentException("文件不存在或不是普通文件: " + path);
    }
    try {
      String content = Files.readString(file);
      int first = content.indexOf(oldString);
      if (first < 0) {
        throw new IllegalArgumentException("原文本在文件中未找到: " + path);
      }
      if (content.indexOf(oldString, first + 1) >= 0) {
        // 多处匹配会改错地方——要求唯一，逼调用方给足上下文
        throw new IllegalArgumentException("原文本在文件中出现多次，无法定位唯一编辑点: " + path);
      }
      Files.writeString(file, content.replace(oldString, newString));
      return "已编辑: " + path;
    } catch (IOException e) {
      throw new UncheckedIOException("编辑文件失败: " + path, e);
    }
  }

  /**
   * 一处精确替换。{@code replaceAll} 为空或 false 时，{@code oldString} 必须在当前文本里唯一出现；为 true
   * 时替换全部不重叠出现，并在结果里带回次数。后一条编辑作用于前一条改完的文本。
   */
  public record Edit(String oldString, String newString, Boolean replaceAll) {}

  @Tool(name = "multi_edit", description = "在一个文件内按顺序应用多处精确替换，全部成功才写入")
  @ToolAttributes(sideEffectClass = SideEffectClass.WRITE)
  public String multiEdit(
      @ToolParam(description = "文件路径") String path,
      @ToolParam(description = "编辑列表，按顺序应用") List<Edit> edits) {
    sandbox.enforce(new SandboxAction(ActionType.FILE_WRITE, path));
    rejectEditCount(edits);
    int[] counts = new int[edits.size()];
    String updated = applyAll(readWholeFile(path), edits, counts);
    writeWholeFile(path, updated);
    return formatMultiEditResult(path, counts);
  }

  @Tool(name = "grep", description = "在指定路径下按正则搜索文件内容，返回匹配的 文件:行号:内容")
  @ToolAttributes(
      readOnly = true,
      parallelizable = true,
      sideEffectClass = SideEffectClass.READ_ONLY)
  public String grep(
      @ToolParam(description = "要搜索的正则表达式") String pattern,
      @ToolParam(description = "搜索根路径（文件或目录）") String path) {
    sandbox.enforce(new SandboxAction(ActionType.FILE_READ, path));
    Path root = Path.of(path);
    if (!Files.exists(root)) {
      throw new IllegalArgumentException("路径不存在: " + path);
    }
    Pattern regex = Pattern.compile(pattern);
    List<String> matches = new ArrayList<>();
    try (Stream<Path> files = Files.walk(root)) {
      for (Path file : (Iterable<Path>) files.filter(Files::isRegularFile)::iterator) {
        if (appendMatches(file, regex, matches)) {
          matches.add(TRUNCATION_NOTE);
          break;
        }
      }
    } catch (IOException e) {
      throw new UncheckedIOException("搜索失败: " + path, e);
    }
    return matches.isEmpty() ? "（无匹配）" : String.join("\n", matches);
  }

  @Tool(name = "glob", description = "在指定目录下按 glob 通配（如 **/*.java）查找文件路径")
  @ToolAttributes(
      readOnly = true,
      parallelizable = true,
      sideEffectClass = SideEffectClass.READ_ONLY)
  public String glob(
      @ToolParam(description = "glob 通配模式，如 **/*.yaml") String pattern,
      @ToolParam(description = "查找根目录") String path) {
    sandbox.enforce(new SandboxAction(ActionType.FILE_READ, path));
    Path root = Path.of(path);
    if (!Files.isDirectory(root)) {
      throw new IllegalArgumentException("目录不存在: " + path);
    }
    PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + pattern);
    List<String> hits = new ArrayList<>();
    try (Stream<Path> files = Files.walk(root)) {
      // 多取一条用于判定「真截断」：恰 200 条时不出现截断标注
      for (Path file : (Iterable<Path>) files.filter(Files::isRegularFile)::iterator) {
        if (!globMatches(matcher, pattern, root.relativize(file))) {
          continue;
        }
        if (hits.size() >= MAX_MATCHES) {
          hits.add(TRUNCATION_NOTE);
          break;
        }
        hits.add(file.toString());
      }
    } catch (IOException e) {
      throw new UncheckedIOException("查找失败: " + path, e);
    }
    return hits.isEmpty() ? "（无匹配）" : String.join("\n", hits);
  }

  /** 空列表或超过 {@link #MAX_EDITS} 直接拒绝。调用点必须在 {@code sandbox.enforce} 之后。 */
  private static void rejectEditCount(List<Edit> edits) {
    if (edits == null || edits.isEmpty()) {
      throw new IllegalArgumentException("edits 为空，拒绝执行（允许 1~" + MAX_EDITS + " 条）");
    }
    if (edits.size() > MAX_EDITS) {
      throw new IllegalArgumentException(
          "edits 超过 " + MAX_EDITS + " 条上限，实际为 " + edits.size() + " 条");
    }
  }

  /** 读全文。文件不存在或不是普通文件时点名路径，且不进入写入。 */
  private static String readWholeFile(String path) {
    Path file = Path.of(path);
    if (!Files.isRegularFile(file)) {
      throw new IllegalArgumentException("文件不存在或不是普通文件: " + path);
    }
    try {
      return Files.readString(file);
    } catch (IOException e) {
      throw new UncheckedIOException("读取文件失败: " + path, e);
    }
  }

  /** 在内存里按顺序应用全部 edit。任一失败直接抛出，调用方不得写盘。出现次数按不重叠替换计，与 {@code String#replace} 一致。 */
  private static String applyAll(String original, List<Edit> edits, int[] counts) {
    String current = original;
    for (int i = 0; i < edits.size(); i++) {
      Applied applied = applyOne(current, edits.get(i), i + 1);
      current = applied.content();
      counts[i] = applied.replacements();
    }
    return current;
  }

  private static Applied applyOne(String content, Edit edit, int index) {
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

  private static void writeWholeFile(String path, String content) {
    try {
      Files.writeString(Path.of(path), content);
    } catch (IOException e) {
      throw new UncheckedIOException("编辑文件失败: " + path, e);
    }
  }

  /** {@code 已编辑 N 处} 的 N 是 edit 条数；每一行再给出该条实际替换了几次。 */
  private static String formatMultiEditResult(String path, int[] counts) {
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

  private record Applied(String content, int replacements) {}

  /** 一次分页读取的结果：窗口内容、文件总行数、窗口后是否还有内容。 */
  private record ReadWindow(List<String> lines, int total, boolean truncated) {}

  /** 逐行匹配追加；返回 true 表示已达上限且仍有新命中（真截断）。单文件读取失败（二进制/非 UTF-8）跳过继续。 */
  private static boolean appendMatches(Path file, Pattern regex, List<String> matches) {
    try {
      List<String> lines = Files.readAllLines(file);
      for (int i = 0; i < lines.size(); i++) {
        if (regex.matcher(lines.get(i)).find()) {
          if (matches.size() >= MAX_MATCHES) {
            return true;
          }
          matches.add(file + ":" + (i + 1) + ":" + lines.get(i));
        }
      }
    } catch (IOException e) {
      // 二进制/非 UTF-8 文件读不出来，跳过而非中断整次搜索
    }
    return false;
  }

  /**
   * Java {@code PathMatcher} 对 {@code **}{@code /} 前缀不匹配 walk 根下的单段相对路径（如 {@code top.txt}），对根目录直接
   * 下的文件补一次去掉该前缀后的匹配。
   */
  private static boolean globMatches(PathMatcher matcher, String pattern, Path relative) {
    if (matcher.matches(relative)) {
      return true;
    }
    if (pattern.startsWith(GLOB_RECURSIVE_PREFIX) && relative.getNameCount() == 1) {
      PathMatcher rest =
          FileSystems.getDefault()
              .getPathMatcher("glob:" + pattern.substring(GLOB_RECURSIVE_PREFIX.length()));
      return rest.matches(relative);
    }
    return false;
  }
}
