package com.sableos.tool.builtin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.filechange.TaskWorkspace;
import com.sableos.core.filechange.TaskWorkspaceContext;
import com.sableos.core.tool.SideEffectClass;
import com.sableos.core.tool.ToolAttributes;
import com.sableos.core.tool.ToolOutputContext;
import com.sableos.core.tool.ToolOutputPublisher;
import com.sableos.core.tool.ToolOutputStream;
import com.sableos.tool.ToolFailureException;
import com.sableos.tool.sandbox.ActionType;
import com.sableos.tool.sandbox.Sandbox;
import com.sableos.tool.sandbox.SandboxAction;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * 内置命令工具：直接执行获准的可执行文件，带超时兜底——命令挂死不能拖死整个 ReAct 循环。
 *
 * <p>白名单校验可执行文件名（SHELL_COMMAND，第一行 enforce）；043 起同一处再按参数策略校验获准子命令与参数范围。 参数作为 argv 直接传给进程，不经 Shell
 * 解释。
 *
 * <p>039 交付三件事，缺一不可：
 *
 * <ul>
 *   <li><b>结构化结果</b>（FR-001 ~ FR-003、FR-010）：固定键 JSON，含 {@code exitCode} / {@code stdout} / {@code
 *       stderr} / {@code terminationStatus} / 两路截断标记；成败只看退出码，非零退出抛 {@link ToolFailureException}
 *       （不可重试），消息里<b>两路输出都给</b>——此前只带 stderr，失败详情只写 stdout 的命令会让模型拿不到诊断；
 *   <li><b>有界采集</b>（FR-004 ~ FR-006）：每路只保留头部 + 尾部两段，中间读入即丢但<b>继续排空</b>；截断标记严格按通道；
 *   <li><b>统一截止</b>（FR-007 ~ FR-009）：{@code System.nanoTime()} 起算一个 deadline，{@code waitFor} 与两路
 *       {@code Future#get} 都只拿剩余时间；剩余 ≤ 0 即按超时处理，不再无界等待（此前「命令已退出、残留子进程攥着管道」会挂到进程树死掉为止）。
 * </ul>
 *
 * <p>两个运维细节保留：stdout/stderr 在 {@code waitFor}
 * 前就并发排空——否则输出超过管道缓冲的命令会写阻塞、被误判超时；超时后先杀子孙再杀自身——只杀父进程会留孤儿继续跑。输出按 {@link Charset#defaultCharset()}
 * 解码（与本地控制台代码页一致，中文 Windows 上是 GBK），不做编码探测。
 *
 * <p>045 起多一件：有运行事件口时，两路排空各接一个 {@link StreamingOutputPump}，把<b>原始字节</b>按行切分后 交给 {@code
 * ToolOutputPublisher} 发布——切分发生在保留裁剪之前，所以中间段也能推出去；脱敏由 core 侧适配器 统一做。发布是旁路：没有发布口（单测直调、无运行上下文）时 pump
 * 为 null，本类行为与 039 完全一致。
 */
public class ShellTools {

  /** 默认超时：30 秒。 */
  static final Duration DEFAULT_TIMEOUT = ShellToolProperties.DEFAULT_TIMEOUT;

  /** 默认每路保留上限（字节），与配置默认值同源。 */
  static final int DEFAULT_MAX_BYTES = ShellToolProperties.DEFAULT_MAX_BYTES;

  /** 结构化结果的终止状态取值：正常退出 / 超时 / 被中断。 */
  static final String STATUS_EXITED = "EXITED";

  static final String STATUS_TIMED_OUT = "TIMED_OUT";
  static final String STATUS_INTERRUPTED = "INTERRUPTED";

  /** 超时清理后给排空线程的收尾预算：只用于把「已经读到内核缓冲里」的部分取出来，不重新等管道关闭。 */
  static final Duration KILL_GRACE = Duration.ofMillis(200);

  private static final ObjectMapper MAPPER = new ObjectMapper();

  /**
   * 排空子进程输出的虚拟线程执行器（宪法 VII），全类共享一个实例。
   *
   * <p><b>刻意不关闭</b>：{@link ExecutorService#close()} 会无限期等待在途任务结束，而「攥着管道的残留子进程」正是 039 要在预算内放手的对象——一旦
   * close，无界等待就被引回来了（{@link #awaitBounded} 里 {@code cancel} 也有同样的陷阱，故同样不用）。 排空线程在 {@code killTree}
   * 关掉写端后读到 EOF 自然退出，不需要显式清理。
   */
  @SuppressWarnings("PMD.ThreadPoolCreationRule") // Java 21 虚拟线程无池参数可配，非 P3C 针对的固定线程池反模式。
  private static final ExecutorService DRAINER = Executors.newVirtualThreadPerTaskExecutor();

  private final Sandbox sandbox;
  private final Duration timeout;
  private final int stdoutMaxBytes;
  private final int stderrMaxBytes;
  private final int publishMaxBytes;

  /** 043：进程创建的唯一入口（可注入替身，便于断言「策略拒绝时启动零次」）。 */
  private final ShellProcessLauncher launcher;

  /**
   * 生产启动器（无状态、可直接共享）。
   *
   * <p>{@code ProcessBuilder} 的构造与 {@code start()} 收在 {@link ProcessBuilderShellLauncher} 里——{@code
   * COMMAND_INJECTION} 的抑制与唯一风险点同处一行，复审时不会找不到落点。 工厂方法让 SpotBugs 不必为「跨模块引用包可见字段」再开豁免。
   */
  public static ShellProcessLauncher defaultLauncher() {
    return ProcessBuilderShellLauncher.INSTANCE;
  }

  /** 既有构造器：默认超时 30 秒、每路 64 KiB（039 之前的可见行为）。 */
  public ShellTools(Sandbox sandbox) {
    this(sandbox, DEFAULT_TIMEOUT);
  }

  /** 既有构造器：只覆盖超时，三个上限取默认值。 */
  ShellTools(Sandbox sandbox, Duration timeout) {
    this(sandbox, timeout, DEFAULT_MAX_BYTES, DEFAULT_MAX_BYTES);
  }

  /** 生产装配入口：四个值都来自 {@code sableos.tools.shell.*}。 */
  public ShellTools(Sandbox sandbox, ShellToolProperties properties) {
    this(
        sandbox,
        properties.timeout(),
        properties.stdoutMaxBytes(),
        properties.stderrMaxBytes(),
        properties.publishMaxBytes());
  }

  /** 043 生产装配入口：在 039 的三个值之外注入进程启动入口；发布上限取默认值。 */
  public ShellTools(
      Sandbox sandbox, ShellToolProperties properties, ShellProcessLauncher launcher) {
    this(
        sandbox,
        properties.timeout(),
        properties.stdoutMaxBytes(),
        properties.stderrMaxBytes(),
        properties.publishMaxBytes(),
        launcher);
  }

  /** 045 之前的可见行为：发布上限取默认值（32 KiB），调用方无需改动。 */
  ShellTools(Sandbox sandbox, Duration timeout, int stdoutMaxBytes, int stderrMaxBytes) {
    this(
        sandbox,
        timeout,
        stdoutMaxBytes,
        stderrMaxBytes,
        ShellToolProperties.DEFAULT_PUBLISH_MAX_BYTES,
        defaultLauncher());
  }

  /** 045 的 5 参形态：只覆盖发布上限，启动入口取生产启动器。 */
  ShellTools(
      Sandbox sandbox,
      Duration timeout,
      int stdoutMaxBytes,
      int stderrMaxBytes,
      int publishMaxBytes) {
    this(sandbox, timeout, stdoutMaxBytes, stderrMaxBytes, publishMaxBytes, defaultLauncher());
  }

  /** 043 的 5 参形态：只注入启动入口，发布上限取默认值。 */
  ShellTools(
      Sandbox sandbox,
      Duration timeout,
      int stdoutMaxBytes,
      int stderrMaxBytes,
      ShellProcessLauncher launcher) {
    this(
        sandbox,
        timeout,
        stdoutMaxBytes,
        stderrMaxBytes,
        ShellToolProperties.DEFAULT_PUBLISH_MAX_BYTES,
        launcher);
  }

  /**
   * 043 + 045 合并后的完整装配：保留上限、发布上限与进程启动入口。
   *
   * <p>两个上限互相独立（见 {@link ShellToolProperties} 的类注释）；启动入口可注入替身，用于断言「策略拒绝时启动零次」。
   */
  ShellTools(
      Sandbox sandbox,
      Duration timeout,
      int stdoutMaxBytes,
      int stderrMaxBytes,
      int publishMaxBytes,
      ShellProcessLauncher launcher) {
    this.sandbox = sandbox;
    this.timeout = (timeout == null) ? DEFAULT_TIMEOUT : timeout;
    this.stdoutMaxBytes = stdoutMaxBytes;
    this.stderrMaxBytes = stderrMaxBytes;
    this.publishMaxBytes = publishMaxBytes;
    this.launcher = (launcher == null) ? defaultLauncher() : launcher;
  }

  @Tool(
      name = "shell",
      description =
          "执行一个已获许可的可执行文件。返回 JSON：exitCode 是进程退出码（成败的唯一判据，0 即成功）；"
              + "stdout / stderr 是两路输出（各自只保留头部与尾部，超限时对应 truncated 标记为 true）；"
              + "terminationStatus 取 EXITED / TIMED_OUT / INTERRUPTED。非零退出、超时、被中断都会以失败返回，"
              + "但仍会带上已收集的输出与退出码，便于直接定位问题。参数以 argv 数组直传，不经 Shell 解释。")
  @ToolAttributes(sideEffectClass = SideEffectClass.WRITE)
  @SuppressFBWarnings(
      value = "COMMAND_INJECTION",
      justification =
          "确认误报（有缓解）：本工具的全部意义就是执行受控外部命令。缓解有四——① 方法第一行 "
              + "sandbox.enforce(SHELL_COMMAND, executable, arguments) 过可执行文件白名单，未获准的程序直接抛 "
              + "SandboxViolationException、进程根本不启动；② 043 在同一处再叠参数策略（ShellArgumentPolicy），"
              + "按结构化 arguments 校验获准子命令与参数范围（含 -c / --exec-path / --upload-pack= 等危险选项），"
              + "未获准的参数组合同样在启动前被拒；③ 参数以 argv 数组直传进程构造器、不经 Shell 解释，"
              + "不存在 shell 元字符注入面（参数策略只是进一步收窄，不放宽 argv 直传这一事实）；"
              + "④ 执行器层还有一道 ToolPreExecutionGuard，拒绝时 tool.execute() 与进程启动均为零次。"
              + "撤销条件：一旦去掉首行 enforce、移除参数策略、或改经 Shell 解释执行，须重新评估并移除本抑制。")
  public String shell(
      @ToolParam(description = "要执行的、已在白名单中的可执行文件") String executable,
      @ToolParam(description = "传给可执行文件的独立参数数组，不支持 shell 语法") List<String> arguments) {
    // 043：参数一并交给沙箱——程序白名单通过后再按获准的子命令 / 参数范围收窄，拒绝时进程零启动。
    sandbox.enforce(new SandboxAction(ActionType.SHELL_COMMAND, executable, arguments));
    List<String> command = new ArrayList<>();
    command.add(executable);
    if (arguments != null) {
      command.addAll(arguments);
    }
    // 025：有活动任务工作区时把子进程工作目录钉到任务根，避免相对路径写回共享工作区。
    TaskWorkspace workspace = TaskWorkspaceContext.current();
    Process process;
    try {
      process = launcher.start(command, workspace == null ? null : workspace.rootPath());
    } catch (IOException e) {
      throw new UncheckedIOException("命令启动失败: " + executable, e);
    }

    // FR-007：整次调用只有一个截止时间，起进程之后立刻起算。
    long deadline = System.nanoTime() + timeout.toNanos();
    // 045：有运行事件口时才建两个发布泵（每通道一个）；没有时 pump 为 null，排空走 039 原路径、零额外分配。
    StreamingOutputPump outPump = newPump(ToolOutputStream.STDOUT);
    StreamingOutputPump errPump = newPump(ToolOutputStream.STDERR);
    // 先起并发排空再 waitFor：管道不被写满阻塞，waitFor 只在「命令真没跑完」时超时。
    // 排空器沿用共享静态实例，**不**调用 close()——ExecutorService#close() 会无限期等在途任务结束，
    // 而「攥着管道的残留子进程」正是我们要在预算内放手的对象，close 会把无界等待又引回来。
    Future<Captured> stdout =
        DRAINER.submit(() -> drain(process.getInputStream(), stdoutMaxBytes, outPump));
    Future<Captured> stderr =
        DRAINER.submit(() -> drain(process.getErrorStream(), stderrMaxBytes, errPump));
    boolean finished;
    try {
      finished = process.waitFor(remainingMillis(deadline), TimeUnit.MILLISECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      killTree(process);
      Captured out = awaitBounded(stdout, KILL_GRACE);
      Captured err = awaitBounded(stderr, KILL_GRACE);
      // 尾段先发、再抛：尾段事件必然早于工具收尾事件。
      closeQuietly(outPump, errPump);
      throw interrupted(executable, out, err);
    }
    if (!finished) {
      // FR-009：先杀子孙再杀自身，然后只在极小预算内把已读到的内容收上来。
      killTree(process);
      Captured out = awaitBounded(stdout, KILL_GRACE);
      Captured err = awaitBounded(stderr, KILL_GRACE);
      closeQuietly(outPump, errPump);
      throw timedOut(executable, out, err);
    }
    // FR-008：命令已退出，但管道可能仍被子进程攥着——收集同样只给剩余预算。
    Captured out = awaitBounded(stdout, remaining(deadline));
    Captured err = awaitBounded(stderr, remaining(deadline));
    if (out == null || err == null) {
      killTree(process);
      out = (out == null) ? awaitBounded(stdout, KILL_GRACE) : out;
      err = (err == null) ? awaitBounded(stderr, KILL_GRACE) : err;
      closeQuietly(outPump, errPump);
      throw timedOut(executable, out, err);
    }
    closeQuietly(outPump, errPump);
    return completed(executable, process.exitValue(), out, err);
  }

  /** 045：只在当前线程装了发布口时创建泵；否则返回 null（039 路径零变化）。 */
  private StreamingOutputPump newPump(ToolOutputStream stream) {
    ToolOutputPublisher publisher = ToolOutputContext.current();
    if (publisher == null || publishMaxBytes <= 0) {
      return null;
    }
    return new StreamingOutputPump(stream, publisher, Charset.defaultCharset(), publishMaxBytes);
  }

  /**
   * 045：收尾两路泵，保证无换行尾段各发布一次。
   *
   * <p>排空线程在 EOF 时已经 close 过一次，这里再调是幂等的；超时 / 中断路径上排空线程可能还没读到 EOF （管道被残留子进程攥着），这次调用就是尾段唯一的出口。
   */
  private static void closeQuietly(StreamingOutputPump... pumps) {
    for (StreamingOutputPump pump : pumps) {
      if (pump == null) {
        continue;
      }
      try {
        pump.close();
      } catch (RuntimeException ignored) {
        // 发布是旁路：收尾异常不得让命令结果失败。
      }
    }
  }

  /** FR-002 / FR-003：成败只看退出码；0 = 成功（stderr 非空也只是警告），非 0 = 不可重试失败且两路都给。 */
  private static String completed(String executable, int exitCode, Captured out, Captured err) {
    CommandResult result = new CommandResult(exitCode, out, err, STATUS_EXITED);
    if (exitCode != 0) {
      throw new ToolFailureException(failureMessage(executable, result), false);
    }
    return toJson(result);
  }

  /** 超时：结果是结构化的 {@code TIMED_OUT}，但仍以失败返回，且保留已收集的输出（FR-009 / FR-010）。 */
  private static ToolFailureException timedOut(String executable, Captured out, Captured err) {
    CommandResult result = new CommandResult(-1, out, err, STATUS_TIMED_OUT);
    return new ToolFailureException(failureMessage(executable, result), false);
  }

  /**
   * 中断：保留既有语义（恢复中断位、杀进程树），但同样走结构化结果（T010）。
   *
   * <p>调用方仍能把「被中断」与「超时」「非零退出」分开——{@code terminationStatus} 取 {@code INTERRUPTED}，
   * 且当前线程的中断位在抛出前已经恢复。
   */
  private static ToolFailureException interrupted(String executable, Captured out, Captured err) {
    CommandResult result = new CommandResult(-1, out, err, STATUS_INTERRUPTED);
    return new ToolFailureException(failureMessage(executable, result), false);
  }

  /**
   * 失败消息：先一句人话点明终止状态与退出码，再贴完整结果 JSON。
   *
   * <p>JSON 里两路输出都在，模型既能读文字也能解析结构；截断时 JSON 的 {@code stdoutTruncated} / {@code stderrTruncated}
   * 会让它知道「后面还有，但没保留」。
   */
  private static String failureMessage(String executable, CommandResult result) {
    String headline =
        switch (result.terminationStatus()) {
          case STATUS_TIMED_OUT -> "命令超时被终止: " + executable;
          case STATUS_INTERRUPTED -> "命令执行被中断: " + executable;
          default -> "命令退出码 " + result.exitCode() + ": " + executable;
        };
    return headline + "\n" + toJson(result);
  }

  private static String toJson(CommandResult result) {
    try {
      return MAPPER.writeValueAsString(result);
    } catch (Exception e) {
      // 兜底：结构化结果序列化失败时不能让整个工具调用变成「输出读取失败」——用最小手工 JSON。
      return "{\"exitCode\":"
          + result.exitCode()
          + ",\"stdout\":\"\",\"stderr\":\"\",\"terminationStatus\":\""
          + result.terminationStatus()
          + "\",\"stdoutTruncated\":"
          + result.stdoutTruncated()
          + ",\"stderrTruncated\":"
          + result.stderrTruncated()
          + "}";
    }
  }

  /** 先递归杀命令派生的子孙进程，再杀命令本身（只 destroyForcibly 主进程会留孤儿继续执行）。 */
  private static void killTree(Process process) {
    process.descendants().forEach(ProcessHandle::destroyForcibly);
    process.destroyForcibly();
  }

  /**
   * 有界读取：只保留头尾两段，中间照读照丢——<b>必须继续排空</b>，否则管道写满后子进程写阻塞，会被误判超时。
   *
   * <p>上限 {@code maxBytes} 拆成「头 {@code maxBytes / 2} + 尾 {@code maxBytes - 头}」；尾部用环形缓冲边读边覆盖，
   * 所以无论输出多大，占用都是常数级。解码在最后一次性做，避免多字节字符被切在两次读之间。
   *
   * <p>截断标记是<b>精确</b>的：只有当尾部缓冲真的被覆盖过（即确有字节被丢弃）才置位。首段恰好填满、总输出却没超过 {@code maxBytes}
   * 的情形保留的是完整内容，不得标记为截断（FR-006）。
   *
   * <p>045：{@code pump} 非 null 时把<b>每一段刚读到的原始字节</b>交给它做增量发布——注意必须在有界保留的裁剪
   * <b>之前</b>喂入，否则中间段（头部与尾部之间读取即丢的部分）永远不会被发布。{@code pump} 为 null 时是本方法 039 的原始路径，零额外分配。
   */
  static Captured drain(InputStream in, int maxBytes, StreamingOutputPump pump) throws IOException {
    int headLimit = maxBytes / 2;
    int tailLimit = maxBytes - headLimit;
    byte[] head = new byte[headLimit];
    int headCount = 0;
    byte[] tail = new byte[tailLimit];
    int tailCount = 0;
    int tailCursor = 0;
    // 尾段累计写入量超过缓冲容量 ⇒ 有字节被覆盖丢弃。用累计量判定，比「是否发生回绕」精确：
    // 恰好填满一轮（写入量 == tailLimit）时一个字节都没丢，不得标记为截断。
    long tailWritten = 0;
    byte[] buffer = new byte[8192];
    int read;
    while ((read = in.read(buffer)) != -1) {
      if (pump != null) {
        pump.accept(buffer, 0, read);
      }
      int offset = 0;
      if (headCount < headLimit) {
        int copy = Math.min(read, headLimit - headCount);
        System.arraycopy(buffer, 0, head, headCount, copy);
        headCount += copy;
        offset = copy;
      }
      int rest = read - offset;
      if (rest <= 0) {
        continue;
      }
      tailWritten += rest;
      // 尾段不足一轮：直接追加；超过一轮：整体覆盖后游标回绕（环形缓冲，天然保留最后 tailLimit 字节）。
      if (rest >= tailLimit) {
        System.arraycopy(buffer, offset + rest - tailLimit, tail, 0, tailLimit);
        tailCount = tailLimit;
        tailCursor = 0;
      } else {
        int first = Math.min(rest, tailLimit - tailCursor);
        System.arraycopy(buffer, offset, tail, tailCursor, first);
        int left = rest - first;
        if (left > 0) {
          System.arraycopy(buffer, offset + first, tail, 0, left);
        }
        tailCursor = (tailCursor + rest) % tailLimit;
        tailCount = Math.min(tailLimit, tailCount + rest);
      }
    }
    if (pump != null) {
      // 读到 EOF：把无换行尾段发一次（幂等，调用方在超时路径上还会再调一次）。
      pump.close();
    }
    byte[] headBytes = Arrays.copyOfRange(head, 0, headCount);
    byte[] tailBytes = orderedTail(tail, tailCount, tailCursor);
    return new Captured(decode(headBytes, tailBytes), tailWritten > tailLimit);
  }

  /** 039 的原始入口：无发布泵。既有两个参数的调用方（含既有测试）行为完全不变。 */
  static Captured drain(InputStream in, int maxBytes) throws IOException {
    return drain(in, maxBytes, null);
  }

  /** 把环形缓冲里「最老 → 最新」的顺序拉直；未满一轮时游标为 0，直接截取。 */
  private static byte[] orderedTail(byte[] tail, int count, int cursor) {
    if (count < tail.length) {
      return Arrays.copyOfRange(tail, 0, count);
    }
    byte[] ordered = new byte[count];
    int oldest = cursor % count;
    int firstPart = count - oldest;
    System.arraycopy(tail, oldest, ordered, 0, firstPart);
    System.arraycopy(tail, 0, ordered, firstPart, oldest);
    return ordered;
  }

  /** 头尾各自解码再拼接：多字节字符可能在接缝处被切开，单独解码各自那一半不会抛（替换为占位符）。 */
  private static String decode(byte[] head, byte[] tail) {
    Charset charset = Charset.defaultCharset();
    return new String(head, charset) + new String(tail, charset);
  }

  /**
   * 有界等待一路输出：预算内拿到返回结果，超预算返回 {@code null}（调用方据此判超时并杀进程树）。
   *
   * <p>返回 {@code null} 而<b>不是</b>空输出：空输出是「管道正常关闭、确实没写东西」，超时是「管道还开着、我们不等了」，
   * 两者混在一处会把超时静默变成一次看似成功的空结果。
   *
   * <p>超时后<b>不阻塞等它结束</b>——等它自己退出就把无界等待又引回来了。{@code cancel(false)} 而<b>不</b>用 {@code
   * cancel(true)}：读管道用的是 {@code InputStream.read}，它不响应中断，置中断位对在途读毫无作用，反而会让后续排空线程一上来就中断；真正的 「停下来」由
   * {@code killTree} 关闭写端完成，排空线程随之读到 EOF 自然退出。
   */
  private static Captured awaitBounded(Future<Captured> future, Duration budget) {
    long nanos = Math.max(0L, budget.toNanos());
    try {
      return future.get(nanos, TimeUnit.NANOSECONDS);
    } catch (TimeoutException e) {
      return null;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return null;
    } catch (ExecutionException e) {
      throw new IllegalStateException("命令输出读取失败: " + safeMessage(e.getCause()), e.getCause());
    }
  }

  /** 剩余预算；已过期返回零（{@code Future#get} 对 0 立即超时，不会退化成无界等待）。 */
  private static Duration remaining(long deadline) {
    long nanos = deadline - System.nanoTime();
    return Duration.ofNanos(Math.max(0L, nanos));
  }

  private static long remainingMillis(long deadline) {
    return Math.max(0L, (deadline - System.nanoTime()) / 1_000_000L);
  }

  private static String safeMessage(Throwable error) {
    return (error == null || error.getMessage() == null) ? "未知原因" : error.getMessage();
  }

  /**
   * 命令结果（固定键，模型直接按名读）。
   *
   * @param exitCode 进程退出码；未正常退出（超时 / 中断）时为 -1
   * @param stdout 标准输出（有界）
   * @param stderr 标准错误（有界）
   * @param terminationStatus {@code EXITED} / {@code TIMED_OUT} / {@code INTERRUPTED}
   * @param stdoutTruncated stdout 是否被截断
   * @param stderrTruncated stderr 是否被截断
   */
  record CommandResult(
      int exitCode,
      String stdout,
      String stderr,
      String terminationStatus,
      boolean stdoutTruncated,
      boolean stderrTruncated) {

    CommandResult(int exitCode, Captured out, Captured err, String terminationStatus) {
      this(
          exitCode,
          orEmpty(out).text(),
          orEmpty(err).text(),
          terminationStatus,
          orEmpty(out).truncated(),
          orEmpty(err).truncated());
    }
  }

  /**
   * 一路输出的采集结果：保留下来的文本 + 是否发生过截断。
   *
   * <p>截断标记严格按通道——这一路没超限就是 {@code false}，与另一路无关（FR-006）。
   */
  record Captured(String text, boolean truncated) {

    static final Captured EMPTY = new Captured("", false);
  }

  /** 中断 / 二次超时时某一路可能一个字节都没收到（{@code awaitBounded} 返回 null），按空输出处理。 */
  private static Captured orEmpty(Captured captured) {
    return (captured == null) ? Captured.EMPTY : captured;
  }
}
