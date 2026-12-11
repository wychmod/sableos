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
import com.sableos.core.filechange.ReadFileVersionTag;
import com.sableos.core.filechange.ReadVersionRecord;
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
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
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

  /** 搜索无命中的占位文案（与「执行失败」严格区分：失败走异常，见 {@link #grep}）。 */
  private static final String NO_MATCH = "（无匹配）";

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

  /** 037 US4：grep / glob 共用的目录排除；空规则即零行为变化。 */
  private final SearchExclusions exclusions;

  /** 遗留构造：直写，不走受保护提交（仅供既有测试与遗留装配）。 */
  public FileTools(Sandbox sandbox) {
    this(sandbox, null, null, null);
  }

  /** 单参构造 + 目录排除（不留快照，仅供测试与遗留装配）。 */
  public FileTools(Sandbox sandbox, SearchExclusions exclusions) {
    this(sandbox, null, null, null, exclusions);
  }

  /** 生产构造：写类方法走受保护提交链路。 */
  public FileTools(
      Sandbox sandbox,
      ProtectedFileCommitter committer,
      FileVersionTracker versionTracker,
      FileChangePolicy policy) {
    this(sandbox, committer, versionTracker, policy, SearchExclusions.NONE);
  }

  /**
   * 生产构造 + 目录排除（037 US4）：{@code exclusions} 为 null 时按不排除处理。
   *
   * <p>排除规则只作用于 {@code grep} / {@code glob} 的文件遍历，写类方法不受影响——它是「搜索范围」而非「访问权限」， 真正的边界仍由 {@code
   * Sandbox} 负责。
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：全部参数都是注入的协作者，本类不暴露它们、也不返回其内部集合。" + "撤销条件：新增暴露这些字段的 getter。")
  public FileTools(
      Sandbox sandbox,
      ProtectedFileCommitter committer,
      FileVersionTracker versionTracker,
      FileChangePolicy policy,
      SearchExclusions exclusions) {
    this.sandbox = sandbox;
    this.committer = committer;
    this.versionTracker = versionTracker;
    this.policy = policy;
    this.exclusions = exclusions == null ? SearchExclusions.NONE : exclusions;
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
    // 044：本次读取绑定自己的内容版本（与 025 的会话级 tracker 分开，按 toolCallId 随结果返回）。
    FileVersion version = recordVersion(path);
    int end = start + window.lines().size() - 1;
    if (window.lines().isEmpty()) {
      // 空文件优先于「起始行超出范围」：默认从第 1 行读一个 0 行文件，应告诉模型它是空的。
      String empty = start == DEFAULT_READ_OFFSET ? "（空文件）" : outOfRange(window.total(), start);
      return withReadVersion(empty, path, start, end, version);
    }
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
    return withReadVersion(out.toString(), path, start, end, version);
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

  @Tool(
      name = "write_file",
      description =
          "新建文件、或需要整文件覆盖时使用（会先清空再写入全文）。"
              + "已存在文件里只改一处、或做精确替换时不要用它：用 edit_file（一处）或 multi_edit（同一文件多处）。"
              + "写前不像 read_file 那样返回旧内容，误用会把文件其余部分整个覆盖掉。")
  @ToolAttributes(sideEffectClass = SideEffectClass.WRITE)
  public String writeFile(
      @ToolParam(description = "要写入的文件路径") String path,
      @ToolParam(description = "要写入的内容") String content) {
    sandbox.enforce(new SandboxAction(ActionType.FILE_WRITE, path));
    if (path == null) {
      // 缺必填参数时框架会先拦截；这里兜住显式 null，避免裸 NPE 让模型无法定位。
      throw new IllegalArgumentException("参数错误：path 不能为 null");
    }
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

  @Tool(
      name = "edit_file",
      description =
          "在已有文件里定位一处做精确替换：把唯一出现的 oldString 换成 newString，其余内容一律不动。"
              + "oldString 在文件里出现 0 次或多次都会失败且零写入。"
              + "同一文件要改多处时用 multi_edit 一次提交，不要连续调多次 edit_file；"
              + "新建文件或整文件重写才用 write_file。")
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
          FileEditTransformer.EditResult applied;
          try {
            applied = FileEditTransformer.apply(before, oldString, newString);
          } catch (IllegalArgumentException e) {
            // 038：失败文案是多行的（含候选行号与下一步指引），路径另起一行，避免接在指引句尾被误读。
            throw new IllegalArgumentException(e.getMessage() + "\n路径: " + path);
          }
          return new ContentTransformResult(
              applied.content(), FileEditTransformer.formatEditResult(path, applied));
        });
  }

  /**
   * 一处精确替换。{@code replaceAll} 为空或 false 时，{@code oldString} 必须在当前文本里唯一出现；为 true
   * 时替换全部不重叠出现，并在结果里带回次数。后一条编辑作用于前一条改完的文本。
   */
  public record Edit(String oldString, String newString, Boolean replaceAll) {}

  @Tool(
      name = "multi_edit",
      description =
          "在同一文件内做多处精确替换，一次提交：edits 按顺序应用，任一条失败则整批拒绝、文件一个字节不变。"
              + "每条 edit 的 oldString 默认必须唯一匹配（可选 replaceAll=true 替换全部），后一条看到前一条改完的文本。"
              + "只有一处改动时用 edit_file；新建或整文件重写用 write_file。")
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
              applied.content(), FileEditTransformer.formatMultiEditResult(path, applied));
        });
  }

  @Tool(
      name = "grep",
      description =
          "在指定路径下按正则搜索文件内容，返回匹配的 文件:行号:内容（最多 200 条）。"
              + "搜索失败（路径不存在、正则非法）会返回错误，与「无匹配」的占位文案区分开。"
              + "依赖 / 构建目录按 sableos.tools.search.exclude 配置在遍历前跳过，结果末尾会附上本次使用的排除规则。")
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
    // 正则非法在这里拦下并点名表达式，由 ToolExecutor 收成失败结果——不会静默变成「无匹配」。
    Pattern regex = compileRegex(pattern);
    List<String> matches = new ArrayList<>();
    boolean traversed = !Files.isRegularFile(root);
    if (!traversed) {
      // 显式点名单个文件时不做目录排除：排除规则只作用于目录遍历。
      if (appendMatches(root, regex, matches)) {
        matches.add(TRUNCATION_NOTE);
      }
    } else {
      visitFiles(
          root,
          "搜索失败",
          file -> {
            if (appendMatches(file, regex, matches)) {
              matches.add(TRUNCATION_NOTE);
              return false;
            }
            return true;
          });
    }
    StringBuilder out = new StringBuilder();
    if (matches.isEmpty()) {
      out.append(NO_MATCH);
    } else {
      out.append(String.join("\n", matches));
    }
    if (traversed) {
      appendExclusionNote(out);
    }
    return out.toString();
  }

  @Tool(
      name = "glob",
      description =
          "在指定目录下按 glob 通配（如 **/*.java）查找文件路径，最多 200 条。"
              + "依赖 / 构建目录按 sableos.tools.search.exclude 配置在遍历前跳过（与 grep 同一套规则），"
              + "结果末尾会附上本次使用的排除规则。")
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
    PathMatcher matcher = compileGlob(pattern);
    List<String> hits = new ArrayList<>();
    visitFiles(
        root,
        "查找失败",
        file -> {
          if (!globMatches(matcher, pattern, root.relativize(file))) {
            return true;
          }
          // 多取一条用于判定「真截断」：恰 200 条时不出现截断标注
          if (hits.size() >= MAX_MATCHES) {
            hits.add(TRUNCATION_NOTE);
            return false;
          }
          hits.add(file.toString());
          return true;
        });
    StringBuilder out = new StringBuilder();
    if (hits.isEmpty()) {
      out.append(NO_MATCH);
    } else {
      out.append(String.join("\n", hits));
    }
    appendExclusionNote(out);
    return out.toString();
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

  /**
   * read_file 之后记两件事（044）：
   *
   * <ol>
   *   <li>会话级追踪器刷新「本会话看到的最新版本」（025 先读后写校验仍用它）；
   *   <li>返回<b>本次读取自己的</b> {@link FileVersion}，由调用方随结果文本一起带出（按 {@code toolCallId} 关联）。
   * </ol>
   *
   * <p>无受保护装配（遗留单参构造 / 单测）时只做本地版本快照：用一个只读快照实现，避免为了「记录版本」而要求装配整条提交链。
   *
   * @return 本次读取版本；读取后目标意外消失或不可读时为 {@code null}（结果照常返回，只是不带版本）
   */
  private FileVersion recordVersion(String path) {
    RunContext run = RunContext.current();
    if (protectionEnabled() && versionTracker != null) {
      FileVersion version = committer.inspect(Path.of(path));
      versionTracker.record(
          run == null ? STANDALONE_RUN : run.sessionId(),
          run == null ? null : run.runId(),
          version);
      return version;
    }
    return fileSystemVersion(Path.of(path)).orElse(null);
  }

  /** 无受保护提交器时的只读版本快照（复用 025 的 {@link FilePaths} 口径，不另写哈希）。 */
  private static Optional<FileVersion> fileSystemVersion(Path file) {
    try {
      Path resolved = FilePaths.resolveRealPath(file.toAbsolutePath().normalize());
      return Optional.of(
          new FileVersion(
              FilePaths.normalize(resolved),
              true,
              FilePaths.sha256(resolved),
              Files.size(resolved),
              null,
              null));
    } catch (IOException | RuntimeException unreadable) {
      return Optional.empty();
    }
  }

  /** 在结果正文尾部追加本次读取的版本元信息（044）；没有版本时原样返回。 */
  private static String withReadVersion(
      String content, String path, int startLine, int endLine, FileVersion version) {
    if (version == null || !version.exists() || version.sha256() == null) {
      return content;
    }
    ReadVersionRecord record =
        new ReadVersionRecord(
            path,
            version.resolvedRealPath(),
            startLine,
            endLine,
            version.sha256(),
            version.sizeBytes(),
            java.time.Instant.now(),
            com.sableos.core.tool.ToolInvocationContext.currentToolCallId());
    return ReadFileVersionTag.append(content, record);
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

  /**
   * 逐行匹配追加；返回 true 表示已达上限且仍有新命中（真截断）。
   *
   * <p><b>037 US3：逐行缓冲读取</b>——用 {@link BufferedReader} 一次只持有一行，峰值内存与文件大小无关（不再 {@code readAllLines}
   * 整文件载入）。输出格式 {@code file:line:content} 与行号口径不变。
   *
   * <p><b>解码失败整文件丢弃</b>：非 UTF-8 / 二进制文件在中途才失败时，本文件已追加的命中会从 {@code matches}
   * 里回滚掉——绝不返回半截结果；已成功读出的其它文件结果保留，搜索继续。
   */
  private static boolean appendMatches(Path file, Pattern regex, List<String> matches) {
    int collectedBefore = matches.size();
    try (BufferedReader reader = Files.newBufferedReader(file)) {
      String line;
      int lineNumber = 0;
      while ((line = reader.readLine()) != null) {
        lineNumber++;
        if (!regex.matcher(line).find()) {
          continue;
        }
        if (matches.size() >= MAX_MATCHES) {
          return true;
        }
        matches.add(file + ":" + lineNumber + ":" + line);
      }
    } catch (IOException e) {
      // 二进制/非 UTF-8 文件读不出来：丢弃本文件半截命中，跳过而非中断整次搜索。
      rollback(matches, collectedBefore);
    }
    return false;
  }

  /** 把 {@code matches} 截回收集前的长度（解码失败时丢弃该文件已收集的全部命中）。 */
  private static void rollback(List<String> matches, int sizeBefore) {
    while (matches.size() > sizeBefore) {
      matches.remove(matches.size() - 1);
    }
  }

  /** 单个普通文件的处理：返回 false 表示调用方要求提前结束遍历。 */
  @FunctionalInterface
  private interface FileAction {
    boolean accept(Path file);
  }

  /**
   * 037 US4：{@code grep} / {@code glob} 共用的文件遍历。
   *
   * <p>用 {@link java.nio.file.Files#walkFileTree}，在 {@code preVisitDirectory}
   * 里对<b>相对路径</b>判定排除规则，命中即 {@link FileVisitResult#SKIP_SUBTREE}——被排除的目录不会被进入，更不会被遍历后再过滤（FR-009）。
   * 搜索根本身永远不参与判定；{@code action} 返回 false 时立即停止（用于 200 条上限的提前收尾）。
   */
  private void visitFiles(Path root, String failureLabel, FileAction action) {
    try {
      Files.walkFileTree(
          root,
          new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
              if (!dir.equals(root) && exclusions.excludes(root.relativize(dir))) {
                return FileVisitResult.SKIP_SUBTREE;
              }
              return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
              // 用 Files.isRegularFile（跟随软链）而非 attrs：037 之前是 Files.walk + Files::isRegularFile，
              // 软链到普通文件的条目当时会被搜到；这里保持同一口径，空配置才是真正的零行为变化（FR-010）。
              if (!Files.isRegularFile(file)) {
                return FileVisitResult.CONTINUE;
              }
              return action.accept(file) ? FileVisitResult.CONTINUE : FileVisitResult.TERMINATE;
            }
          });
    } catch (IOException e) {
      throw new UncheckedIOException(failureLabel + ": " + root, e);
    }
  }

  /**
   * 037 US2 / FR-005：编译搜索正则，非法时抛出点名表达式的 {@link IllegalArgumentException}。
   *
   * <p>「正则写错」是执行失败，不是「搜索无命中」；两者在结果里必须能分开，模型才知道该改表达式还是该换路径。
   */
  private static Pattern compileRegex(String pattern) {
    try {
      return Pattern.compile(pattern);
    } catch (java.util.regex.PatternSyntaxException e) {
      throw new IllegalArgumentException(
          "正则表达式不合法: " + pattern + "（" + e.getDescription() + "）", e);
    }
  }

  /** 037 US2：编译 glob，非法时抛出点名通配符的 {@link IllegalArgumentException}（同样区别于「无匹配」）。 */
  private static PathMatcher compileGlob(String pattern) {
    try {
      return FileSystems.getDefault().getPathMatcher("glob:" + pattern);
    } catch (RuntimeException e) {
      throw new IllegalArgumentException("glob 通配符不合法: " + pattern + "（" + e.getMessage() + "）", e);
    }
  }

  /** 037 US4 / FR-012：在结果末尾说明本次使用的排除规则；没有配置时什么都不加（空配置零行为变化）。 */
  private void appendExclusionNote(StringBuilder out) {
    if (exclusions.isEmpty()) {
      return;
    }
    out.append('\n')
        .append("（已按 sableos.tools.search.exclude 排除目录: ")
        .append(String.join(", ", exclusions.rules()))
        .append("）");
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
