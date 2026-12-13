package com.sableos.channel.cli;

import com.sableos.core.run.RunEvent;
import com.sableos.core.terminal.TerminalRenderMode;
import com.sableos.core.terminal.TerminalViewMode;
import java.io.PrintStream;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 消费 018 {@link RunEvent} 并按序渲染（026）。
 *
 * <p>{@link TerminalRenderMode#TTY_RICH} 输出 ANSI 样式；{@link TerminalRenderMode#PLAIN} 严格不输出任何 {@code
 * \u001B}。写输出用 {@link ReentrantLock} 串行化，避免与 {@code ask_user} 提示混行。
 */
public final class RunEventRenderer {

  private static final String RESET = "\u001B[0m";
  private static final String DIM = "\u001B[2m";
  private static final String YELLOW = "\u001B[33m";
  private static final String GREEN = "\u001B[32m";
  private static final String RED = "\u001B[31m";
  private static final String NEWLINE = "\n";
  private static final String RUN_STATUS_COMPLETED = "COMPLETED";
  private static final String MAX_ITERATIONS_REASON = "MAX_ITERATIONS";

  /** 035 US3：同一只读工具连续同类失败被提前收尾。 */
  private static final String REPEATED_FAILURE_REASON = "REPEATED_FAILURE";

  private static final String REPEATED_FAILURE_LABEL = "同一工具连续失败，已停止";

  /** 041：请求模型后、首段文本前的阶段提示（仅 DETAIL 视图）。 */
  private static final String MODEL_REQUESTED_LABEL = "正在请求模型";

  /** 041：已收到工具请求、正在执行（仅 DETAIL 视图；COMPACT 保留既有「执行中」）。 */
  private static final String TOOL_REQUEST_LABEL = "正在处理工具请求";

  /** 041：审批型工具挂起；与 ask_user 的「等待输入」分开。 */
  private static final String WAITING_APPROVAL_LABEL = "等待审批";

  private static final String WAITING_INPUT_LABEL = "等待输入";

  /** 041：审批结论。批准后工具才真正执行，拒绝后不会执行。 */
  private static final String APPROVED_EXECUTING_LABEL = "已批准执行";

  private static final String DENIED_LABEL = "已拒绝";
  private static final String RESUMED_LABEL = "继续执行";

  /** 041：工具结果摘要被后端截断（{@code TOOL_FINISHED.truncated}）。 */
  private static final String TRUNCATED_LABEL = "预览已截断";

  /** 045：该通道的实时输出已达发布上限，后续不再推送（与「摘要被截断」不是一回事）。 */
  private static final String OUTPUT_LIMIT_LABEL = "实时输出已达上限，后续不再显示";

  /** 045：{@code TOOL_OUTPUT.stream} 的两个取值，与服务端 {@code ToolOutputStream} 同源。 */
  private static final String STDOUT_CHANNEL = "stdout";

  private static final String STDERR_CHANNEL = "stderr";

  private static final String APPROVAL_TYPE = "APPROVAL";
  private static final String APPROVED_STATUS = "APPROVED";
  private static final String DENIED_STATUS = "DENIED";

  /** 041：DETAIL 视图的上一阶段；用于抑制同一阶段的连续重复提示（如 032 的多次物理尝试）。 */
  private enum Stage {
    MODEL,
    TOOL,
    WAITING_APPROVAL,
    WAITING_INPUT,
    APPROVED_EXECUTING,
    DENIED,
    RESUMED
  }

  /**
   * 035：撞满轮数时给用户看的中文文案。
   *
   * <p>与 {@code ReActLoop.MAX_ITERATIONS_REPLY} 同文但各自持有：前者是写进会话/stdout 的答复正文，这里是终端上的状态提示，
   * 两者生命周期不同（答复会被存档，提示只在这一屏），不应耦合成一个常量。
   */
  private static final String MAX_ITERATIONS_LABEL = "达到最大轮数，已停止";

  private final PrintStream out;
  private final TerminalRenderMode renderMode;
  private final AtomicReference<TerminalViewMode> viewMode =
      new AtomicReference<>(TerminalViewMode.COMPACT);
  private final ReentrantLock writeLock = new ReentrantLock();
  private final StringBuilder pendingText = new StringBuilder();

  /**
   * 053：正文 / 围栏代码块 / 表格的块状态机。
   *
   * <p>普通正文行立即输出；进入围栏或表格后缓冲，块收尾时一次排版——工具事件与运行终态到达时先 flush 未闭合块 （按原文输出）， 与既有 {@link #pendingText}
   * 的「先 flush 再渲染事件」语义一致。
   */
  private final MarkdownBlockRenderer blockRenderer;

  /**
   * 045：各通道「最后一段还没换行」的增量。
   *
   * <p>只有 DETAIL 视图会填充：COMPACT 完全不碰增量输出（既有输出零变化）。残留段在该工具的 {@code TOOL_FINISHED}
   * 到达时补一行，随后清空——因此「无换行尾段」在终端上仍然是完整的一行。
   */
  private final Map<String, String> toolOutputCarry = new HashMap<>();

  private String currentRunId;
  private long lastSeq;
  private Stage lastStage;

  /**
   * 041：刚被拒绝的审批请求，其 {@code TOOL_STARTED}/{@code TOOL_FINISHED} 由 {@code applyInteraction} 紧接着补发。
   *
   * <p>抑制只作用于**下一条** {@code TOOL_STARTED}：{@code RUN_RESUMED} 的负载不带 {@code toolCallId}（只有 requestId
   * / interactionType / decisionStatus），而恢复路径只处理挂起的那一个调用、再继续后续工具，所以「下一条」 就是被拒绝的那一条。
   */
  private boolean suppressNextToolStart;

  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：PrintStream 是构造注入的共享输出协作者，本类只在写锁内使用且不向调用方暴露；" + "终端渲染必须与交互循环共享同一输出端。")
  public RunEventRenderer(PrintStream out, TerminalRenderMode renderMode) {
    this.out = Objects.requireNonNull(out, "out 不能为空");
    this.renderMode = renderMode == null ? TerminalRenderMode.PLAIN : renderMode;
    this.blockRenderer = new MarkdownBlockRenderer(this.renderMode == TerminalRenderMode.TTY_RICH);
  }

  /** 按事件到达顺序渲染一条事件；未知非终态事件静默跳过。 */
  @SuppressWarnings("PMD.SwitchStatementRule")
  public void onEvent(RunEvent event) {
    if (event == null || event.type() == null) {
      return;
    }
    writeLock.lock();
    try {
      if (currentRunId == null || !currentRunId.equals(event.runId())) {
        flushPending();
        currentRunId = event.runId();
        lastSeq = 0;
        lastStage = null;
        suppressNextToolStart = false;
        toolOutputCarry.clear();
      }
      if (event.seq() > lastSeq) {
        lastSeq = event.seq();
      }
      switch (event.type()) {
        case TEXT_DELTA -> appendText(asString(event.payload().get("text")));
        case RUN_ACCEPTED -> {
          flushPending();
          if (viewMode.get() == TerminalViewMode.DETAIL) {
            line(dim("[run:" + shortId(event.runId()) + "] 已受理"));
          }
        }
        case TOOL_STARTED -> {
          flushPending();
          renderToolStarted(event);
        }
        case TOOL_FINISHED -> {
          flushPending();
          flushToolOutputCarry(event);
          renderToolFinished(event);
        }
        case TOOL_OUTPUT -> renderToolOutput(event);
        case MODEL_REQUESTED -> {
          // 041：每轮模型请求前都会发；连续出现（含 032 的多次物理尝试）只提示一次。
          flushPending();
          renderModelRequested();
        }
        case RUN_WAITING -> {
          flushPending();
          renderWaiting(event);
        }
        case RUN_RESUMED -> {
          flushPending();
          renderResumed(event);
        }
        case RUN_TERMINAL -> {
          flushPending();
          flushAllToolOutputCarry();
          renderTerminal(event);
        }
        default -> {
          // 未知非终态：静默跳过，序号已经记录。
        }
      }
    } finally {
      writeLock.unlock();
    }
  }

  public TerminalViewMode switchView(TerminalViewMode target) {
    TerminalViewMode next = target == null ? TerminalViewMode.COMPACT : target;
    viewMode.set(next);
    return next;
  }

  public TerminalViewMode toggleView() {
    return viewMode.updateAndGet(
        current ->
            current == TerminalViewMode.COMPACT
                ? TerminalViewMode.DETAIL
                : TerminalViewMode.COMPACT);
  }

  public TerminalViewMode currentView() {
    return viewMode.get();
  }

  public TerminalRenderMode renderMode() {
    return renderMode;
  }

  private void appendText(String text) {
    if (text == null || text.isEmpty()) {
      return;
    }
    // 041：已经收到正文，说明本次模型请求结束；下一轮的「正在请求模型」要重新提示。
    lastStage = null;
    pendingText.append(text.replace("\r\n", NEWLINE).replace('\r', '\n'));
    int newline;
    while ((newline = pendingText.indexOf(NEWLINE)) >= 0) {
      String line = pendingText.substring(0, newline);
      pendingText.delete(0, newline + 1);
      renderTextLine(line);
    }
  }

  /**
   * 把还没换行的一段文本按完整行处理，并把未收尾的块按原文吐出。
   *
   * <p>053：块缓冲也在这里收口——工具事件、运行终态与换 run 都复用本方法，因此「先 flush 再渲染事件」的语义不变。
   */
  private void flushPending() {
    if (!pendingText.isEmpty()) {
      String remainder = pendingText.toString();
      pendingText.setLength(0);
      renderTextLine(remainder);
    }
    flushBlock();
  }

  /** 未闭合的围栏或未结束的表格按原文逐行输出；无缓冲时零输出。 */
  private void flushBlock() {
    for (String rendered : blockRenderer.flush()) {
      line(rendered);
    }
  }

  private void renderTextLine(String line) {
    for (String rendered : blockRenderer.acceptLine(line)) {
      line(rendered);
    }
  }

  private void renderModelRequested() {
    if (viewMode.get() != TerminalViewMode.DETAIL || lastStage == Stage.MODEL) {
      return;
    }
    lastStage = Stage.MODEL;
    line(dim("[" + MODEL_REQUESTED_LABEL + "]"));
  }

  private void renderWaiting(RunEvent event) {
    String interactionType = asString(event.payload().get("interactionType"));
    if (viewMode.get() == TerminalViewMode.DETAIL && APPROVAL_TYPE.equals(interactionType)) {
      String toolName = asString(event.payload().get("toolName"));
      String target = asString(event.payload().get("paramsSummary"));
      StringBuilder message = new StringBuilder("[" + WAITING_APPROVAL_LABEL + "]");
      if (toolName != null && !toolName.isBlank()) {
        message.append(' ').append(toolName);
      }
      if (target != null && !target.isBlank()) {
        message.append(" (").append(target).append(')');
      }
      lastStage = Stage.WAITING_APPROVAL;
      line(
          renderMode == TerminalRenderMode.TTY_RICH
              ? YELLOW + message + RESET
              : message.toString());
      return;
    }
    lastStage = Stage.WAITING_INPUT;
    line("[" + WAITING_INPUT_LABEL + "]");
  }

  private void renderResumed(RunEvent event) {
    String decision = asString(event.payload().get("decisionStatus"));
    if (viewMode.get() == TerminalViewMode.DETAIL && APPROVED_STATUS.equals(decision)) {
      lastStage = Stage.APPROVED_EXECUTING;
      line(
          renderMode == TerminalRenderMode.TTY_RICH
              ? GREEN + "[" + APPROVED_EXECUTING_LABEL + "]" + RESET
              : "[" + APPROVED_EXECUTING_LABEL + "]");
      return;
    }
    if (viewMode.get() == TerminalViewMode.DETAIL && DENIED_STATUS.equals(decision)) {
      lastStage = Stage.DENIED;
      suppressNextToolStart = true;
      line(
          renderMode == TerminalRenderMode.TTY_RICH
              ? RED + "[" + DENIED_LABEL + "]" + RESET
              : "[" + DENIED_LABEL + "]");
      return;
    }
    lastStage = Stage.RESUMED;
    line("[" + RESUMED_LABEL + "]");
  }

  private void renderToolStarted(RunEvent event) {
    String toolName = asString(event.payload().get("toolName"));
    String preview = asString(event.payload().get("argumentPreview"));
    boolean detail = viewMode.get() == TerminalViewMode.DETAIL;
    boolean suppressed = suppressNextToolStart;
    // 无论当前视图都消费掉标记：否则在 COMPACT 下留下的标记会误伤之后切到 DETAIL 的第一条工具提示。
    suppressNextToolStart = false;
    if (detail && suppressed) {
      // 041：被拒绝的调用不会进入 execute()，紧跟着的 TOOL_FINISHED 已带工具名与「审批已拒绝」，
      // 这里再说「正在处理」会与事实相反。只跳过这一条，同批其它工具的提示照常。
      return;
    }
    StringBuilder message =
        new StringBuilder("[工具] ")
            .append(toolName)
            .append(detail ? ' ' : " 执行中...")
            .append(detail ? TOOL_REQUEST_LABEL : "");
    if (detail && preview != null && !preview.isBlank()) {
      message.append(" (").append(preview).append(')');
    }
    if (detail) {
      lastStage = Stage.TOOL;
    }
    line(renderMode == TerminalRenderMode.TTY_RICH ? YELLOW + message + RESET : message.toString());
  }

  /**
   * 045：工具增量输出。**仅 DETAIL 视图**渲染，按 {@code [stdout] } / {@code [stderr] } 前缀逐行输出； COMPACT
   * 完全不输出（既有输出零变化）。
   *
   * <p>文本在服务端已脱敏，这里只做换行归一与行切分。没有换行的残段留在 {@link #toolOutputCarry} 里， 等该工具的 {@code TOOL_FINISHED}
   * 到达时补一行——这样无换行尾段在终端上仍然是完整的一行、且只出现一次。
   */
  private void renderToolOutput(RunEvent event) {
    if (viewMode.get() != TerminalViewMode.DETAIL) {
      return;
    }
    String text = asString(event.payload().get("text"));
    if (text == null || text.isEmpty()) {
      return;
    }
    String toolCallId = asString(event.payload().get("toolCallId"));
    String channel = channelLabel(asString(event.payload().get("stream")));
    String key = (toolCallId == null ? "" : toolCallId) + '|' + channel;
    boolean truncated = Boolean.TRUE.equals(event.payload().get("truncated"));
    StringBuilder buffer = new StringBuilder(toolOutputCarry.getOrDefault(key, ""));
    buffer.append(text.replace("\r\n", NEWLINE).replace('\r', '\n'));
    int newline;
    while ((newline = buffer.indexOf(NEWLINE)) >= 0) {
      emitToolOutputLine(channel, buffer.substring(0, newline));
      buffer.delete(0, newline + 1);
    }
    if (buffer.length() == 0) {
      toolOutputCarry.remove(key);
    } else {
      toolOutputCarry.put(key, buffer.toString());
    }
    if (truncated) {
      // 发布上限提示：单独一行，且与正文区分，避免被当成命令的真实输出。
      line(dim("[" + channel + "] " + OUTPUT_LIMIT_LABEL));
    }
  }

  /** 该工具收尾：把它两路残段各补一行，然后清掉。 */
  private void flushToolOutputCarry(RunEvent event) {
    if (viewMode.get() != TerminalViewMode.DETAIL || toolOutputCarry.isEmpty()) {
      return;
    }
    String toolCallId = asString(event.payload().get("toolCallId"));
    String prefix = (toolCallId == null ? "" : toolCallId) + '|';
    for (String channel : new String[] {STDOUT_CHANNEL, STDERR_CHANNEL}) {
      String remainder = toolOutputCarry.remove(prefix + channel);
      if (remainder != null && !remainder.isEmpty()) {
        emitToolOutputLine(channel, remainder);
      }
    }
  }

  /** 运行收尾：把任何还没补出的残段全部补出（异常路径兜底，保证不丢文字）。 */
  private void flushAllToolOutputCarry() {
    if (toolOutputCarry.isEmpty()) {
      return;
    }
    for (String channel : new String[] {STDOUT_CHANNEL, STDERR_CHANNEL}) {
      String suffix = '|' + channel;
      for (Map.Entry<String, String> entry : Map.copyOf(toolOutputCarry).entrySet()) {
        if (!entry.getKey().endsWith(suffix)) {
          continue;
        }
        toolOutputCarry.remove(entry.getKey());
        emitToolOutputLine(channel, entry.getValue());
      }
    }
  }

  private void emitToolOutputLine(String channel, String text) {
    line(dim("[" + channel + "] ") + text);
  }

  private static String channelLabel(String stream) {
    // 通道取值由服务端枚举固定为 stdout / stderr，不依赖 toLowerCase 的 Unicode 区域语义。
    return STDERR_CHANNEL.equals(stream) ? STDERR_CHANNEL : STDOUT_CHANNEL;
  }

  private void renderToolFinished(RunEvent event) {
    String toolName = asString(event.payload().get("toolName"));
    boolean success = Boolean.TRUE.equals(event.payload().get("success"));
    String duration = asString(event.payload().get("durationMs"));
    String summary = asString(event.payload().get("summary"));
    boolean truncated = Boolean.TRUE.equals(event.payload().get("truncated"));
    boolean detail = viewMode.get() == TerminalViewMode.DETAIL;
    StringBuilder message =
        new StringBuilder("[工具] ")
            .append(toolName)
            .append(success ? " 成功" : " 失败")
            .append(" (")
            .append(duration == null ? "0" : duration)
            .append("ms)");
    if (detail && summary != null && !summary.isBlank()) {
      message.append(": ").append(summary);
    }
    if (detail && truncated) {
      // 041：只表示后端摘要被截断，与工具本身的成败无关。
      message.append("（").append(TRUNCATED_LABEL).append("）");
    }
    if (detail) {
      lastStage = null;
    }
    if (renderMode == TerminalRenderMode.TTY_RICH) {
      line((success ? GREEN : RED) + message + RESET);
    } else {
      line(message.toString());
    }
  }

  private void renderTerminal(RunEvent event) {
    String status = asString(event.payload().get("status"));
    String terminalReason = asString(event.payload().get("terminalReason"));
    String errorMessage = asString(event.payload().get("errorMessage"));
    boolean partial = Boolean.TRUE.equals(event.payload().get("partialOutputIncomplete"));
    if (!RUN_STATUS_COMPLETED.equals(status)) {
      String message = "[运行结束:" + status + "]" + (errorMessage == null ? "" : " " + errorMessage);
      line(renderMode == TerminalRenderMode.TTY_RICH ? RED + message + RESET : message);
    } else if (MAX_ITERATIONS_REASON.equals(terminalReason)) {
      // 035：撞满轮数被强制收尾仍是 COMPLETED 终态，但必须让用户看出「被停」和「答完」的区别。
      String message = "[" + MAX_ITERATIONS_LABEL + "]";
      line(renderMode == TerminalRenderMode.TTY_RICH ? YELLOW + message + RESET : message);
    } else if (REPEATED_FAILURE_REASON.equals(terminalReason)) {
      // 035 US3：同一只读工具连续同类失败被提前收尾，同样不能显示成自然答完；
      // errorMessage 里带工具调用 ID 与脱敏摘要，直接展示便于回查。
      String message =
          "[" + REPEATED_FAILURE_LABEL + "]" + (errorMessage == null ? "" : " " + errorMessage);
      line(renderMode == TerminalRenderMode.TTY_RICH ? YELLOW + message + RESET : message);
    }
    if (partial) {
      line("[输出未完成]");
    }
  }

  private String dim(String value) {
    return renderMode == TerminalRenderMode.TTY_RICH ? DIM + value + RESET : value;
  }

  private void line(String value) {
    out.println(value);
    out.flush();
  }

  private static String shortId(String runId) {
    if (runId == null) {
      return "-";
    }
    return runId.length() <= 8 ? runId : runId.substring(0, 8);
  }

  private static String asString(Object value) {
    return value == null ? null : value.toString();
  }
}
