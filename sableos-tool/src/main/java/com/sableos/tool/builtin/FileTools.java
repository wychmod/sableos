package com.sableos.tool.builtin;

import com.sableos.core.filechange.ApprovalBindingContext;
import com.sableos.core.filechange.ContentTransformResult;
import com.sableos.core.filechange.FileChangePolicy;
import com.sableos.core.filechange.FileCommitRequest;
import com.sableos.core.filechange.FileCommitResult;
import com.sableos.core.filechange.FileOperationType;
import com.sableos.core.filechange.FilePaths;
import com.sableos.core.filechange.FileVersion;
import com.sableos.core.filechange.FileVersionConflictException;
import com.sableos.core.filechange.FileVersionTracker;
import com.sableos.core.filechange.ProtectedFileCommitter;
import com.sableos.core.filechange.TaskWorkspace;
import com.sableos.core.filechange.TaskWorkspaceContext;
import com.sableos.core.filechange.TrackedFileVersion;
import com.sableos.core.filechange.VersionCheckMode;
import com.sableos.core.run.RunContext;
import com.sableos.core.tool.SideEffectClass;
import com.sableos.core.tool.ToolAttributes;
import com.sableos.tool.sandbox.ActionType;
import com.sableos.tool.sandbox.Sandbox;
import com.sableos.tool.sandbox.SandboxAction;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * 内置文件工具（read_file / write_file / list_dir / edit_file / multi_edit / grep / glob）。
 *
 * <p>硬规矩：每个方法第一行过 {@code sandbox.enforce} 路径白名单——校验不过异常拦下，文件根本不碰（契约 S1）。 7 个 {@code @Tool}
 * 方法的名称、参数与返回文案在 025 中<b>零变化</b>。
 *
 * <p>025 起写类方法经 {@link ProtectedFileCommitter} 提交：先读后写校验、版本校验、审批绑定复核、写前快照与原子落盘。 生产装配用 {@link
 * #FileTools(Sandbox, ProtectedFileCommitter, FileVersionTracker, FileChangePolicy)}；
 * 单参构造只为既有测试与遗留装配保留（直写、不留快照与回退记录）。
 */
public class FileTools {

  /** grep / glob 单次返回上限，防超大目录撑爆上下文。 */
  private static final int MAX_MATCHES = 200;

  /** read_file 缺省起始行（1 起算）。 */
  private static final int DEFAULT_READ_OFFSET = 1;

  /** read_file 单次最多返回的行数，也是缺省 limit。 */
  private static final int MAX_READ_LINES = 2000;

  /** 行号右对齐宽度：{@code %6d}。 */
  private static final int LINE_NUMBER_WIDTH = 6;

  /** 截断标注：到限且仍有命中时追加。 */
  private static final String TRUNCATION_NOTE = "...（已达 " + MAX_MATCHES + " 条上限，结果截断）";

  /** glob 递归前缀；Java PathMatcher 对根下单段相对路径需去掉后再补匹配。 */
  private static final String GLOB_RECURSIVE_PREFIX = "**/";

  private static final String WRITE_FILE = "write_file";
  private static final String EDIT_FILE = "edit_file";
  private static final String MULTI_EDIT = "multi_edit";
  private static final String STANDALONE_RUN = "standalone";

  private final Sandbox sandbox;
  private final ProtectedFileCommitter committer;
  private final FileVersionTracker versionTracker;
  private final FileChangePolicy policy;

  /** 遗留构造：直写，不走受保护提交（仅供既有测试与遗留装配）。 */
  public FileTools(Sandbox sandbox) {
    this(sandbox, null, null, null);
  }

  /** 生产构造：写类方法走受保护提交链路。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：全部参数都是注入的协作者，本类不暴露它们、也不返回其内部集合。" + "撤销条件：新增暴露这些字段的 getter。")
  public FileTools(
      Sandbox sandbox,
      ProtectedFileCommitter committer,
      FileVersionTracker versionTracker,
      FileChangePolicy policy) {
    this.sandbox = sandbox;
    this.committer = committer;
    this.versionTracker = versionTracker;
    this.policy = policy;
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
    recordVersion(path);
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
    String target = FileEditTransformer.writeContent(content);
    return commitWrite(
        path,
        WRITE_FILE,
        FileOperationType.WRITE,
        before -> new ContentTransformResult(target, "已写入: " + path));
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
    return commitWrite(
        path,
        EDIT_FILE,
        FileOperationType.EDIT,
        before -> {
          if (!Files.isRegularFile(Path.of(path))) {
            throw new IllegalArgumentException("文件不存在或不是普通文件: " + path);
          }
          String updated;
          try {
            updated = FileEditTransformer.applyEdit(before, oldString, newString);
          } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(e.getMessage() + ": " + path);
          }
          return new ContentTransformResult(updated, "已编辑: " + path);
        });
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
    return commitWrite(
        path,
        MULTI_EDIT,
        FileOperationType.MULTI_EDIT,
        before -> {
          if (!Files.isRegularFile(Path.of(path))) {
            throw new IllegalArgumentException("文件不存在或不是普通文件: " + path);
          }
          FileEditTransformer.MultiEditResult applied =
              FileEditTransformer.applyMultiEdit(before, edits);
          return new ContentTransformResult(
              applied.content(), FileEditTransformer.formatMultiEditResult(path, applied.counts()));
        });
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

  // ---------- 025 受保护提交 ----------

  /**
   * 写类方法的统一入口：受保护装配下走 {@link ProtectedFileCommitter}，遗留构造下退化为直写（行为与 025 之前一致）。
   *
   * <p>{@code before} 入参是临界区锁内读到的当前全文；变换失败直接抛出，磁盘零写入。
   */
  private String commitWrite(
      String path,
      String toolName,
      FileOperationType operationType,
      java.util.function.Function<String, ContentTransformResult> transformer) {
    if (!protectionEnabled()) {
      // 应急止血开关（sableos.filechange.enabled=false）：退回直写，只保留沙箱边界。
      return legacyWrite(path, transformer);
    }
    Path requested = Path.of(path);
    FileVersion current = committer.inspect(requested);
    VersionCheckMode mode = resolveMode(requested, current);
    FileVersion expected =
        mode == VersionCheckMode.REQUIRE_VERSION_MATCH ? trackedVersion(path) : null;
    if (mode == VersionCheckMode.REQUIRE_VERSION_MATCH && expected == null) {
      throw new FileVersionConflictException(
          FilePaths.normalize(FilePaths.resolveRealPath(requested.toAbsolutePath().normalize())),
          FileVersion.ABSENT_HASH,
          current.hashOrAbsent());
    }
    RunContext run = RunContext.current();
    TaskWorkspace workspace = TaskWorkspaceContext.current();
    FileOperationType resolvedOperation =
        operationType == FileOperationType.WRITE && !current.exists()
            ? FileOperationType.CREATE
            : operationType;
    FileCommitResult result =
        committer.commit(
            new FileCommitRequest(
                run == null ? STANDALONE_RUN : run.runId(),
                run == null ? STANDALONE_RUN : run.sessionId(),
                workspace == null ? null : workspace.workspaceId(),
                null,
                toolName,
                resolvedOperation,
                requested,
                mode,
                expected,
                ApprovalBindingContext.current(),
                false,
                transformer));
    return result.summaryMessage();
  }

  private VersionCheckMode resolveMode(Path requested, FileVersion current) {
    if (policy == null) {
      return current.exists()
          ? VersionCheckMode.UNATTENDED_OVERWRITE
          : VersionCheckMode.MUST_NOT_EXIST;
    }
    boolean interactive = RunContext.current() != null && RunContext.current().interactiveEnabled();
    return policy.resolveMode(
        FilePaths.resolveRealPath(requested.toAbsolutePath().normalize()),
        current.exists(),
        interactive);
  }

  /** 会话已读 / 已提交版本；未读过即返回 {@code null}，由调用方转成版本冲突。 */
  private FileVersion trackedVersion(String path) {
    if (versionTracker == null) {
      return null;
    }
    RunContext run = RunContext.current();
    String sessionId = run == null ? STANDALONE_RUN : run.sessionId();
    Optional<TrackedFileVersion> tracked =
        versionTracker.find(
            sessionId, FilePaths.resolveRealPath(Path.of(path).toAbsolutePath().normalize()));
    return tracked.map(TrackedFileVersion::version).orElse(null);
  }

  /** 受保护提交是否启用：未装配提交器或总开关关闭时退回直写。 */
  private boolean protectionEnabled() {
    if (committer == null) {
      return false;
    }
    return policy == null || policy.protectionEnabled();
  }

  /** read_file 之后把当前版本记进会话追踪器，供后续写操作做「先读后写」校验。 */
  private void recordVersion(String path) {
    if (!protectionEnabled() || versionTracker == null) {
      return;
    }
    RunContext run = RunContext.current();
    versionTracker.record(
        run == null ? STANDALONE_RUN : run.sessionId(),
        run == null ? null : run.runId(),
        committer.inspect(Path.of(path)));
  }

  /** 遗留直写路径（无受保护提交器时）：保持 025 之前的行为，不留快照与回退记录。 */
  private static String legacyWrite(
      String path, java.util.function.Function<String, ContentTransformResult> transformer) {
    String before = "";
    Path file = Path.of(path);
    if (Files.isRegularFile(file)) {
      try {
        before = Files.readString(file);
      } catch (IOException e) {
        throw new UncheckedIOException("读取文件失败: " + path, e);
      }
    }
    ContentTransformResult transformed = transformer.apply(before);
    try {
      // 不自动建父目录（spec 边界）：父目录缺失即失败点名，由模型显式决定目录结构
      Files.writeString(file, transformed.newContent());
      return transformed.summaryMessage();
    } catch (IOException e) {
      throw new UncheckedIOException("写入文件失败: " + path, e);
    }
  }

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
