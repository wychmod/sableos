package com.sableos.channel.cli;

import com.sableos.core.run.RunEvent;
import com.sableos.core.terminal.TerminalRenderMode;
import com.sableos.core.terminal.TerminalViewMode;
import java.io.PrintStream;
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

  private String currentRunId;
  private long lastSeq;

  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：PrintStream 是构造注入的共享输出协作者，本类只在写锁内使用且不向调用方暴露；" + "终端渲染必须与交互循环共享同一输出端。")
  public RunEventRenderer(PrintStream out, TerminalRenderMode renderMode) {
    this.out = Objects.requireNonNull(out, "out 不能为空");
    this.renderMode = renderMode == null ? TerminalRenderMode.PLAIN : renderMode;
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
          renderToolFinished(event);
        }
        case RUN_WAITING -> {
          flushPending();
          line("[等待输入]");
        }
        case RUN_RESUMED -> {
          flushPending();
          line("[继续执行]");
        }
        case RUN_TERMINAL -> {
          flushPending();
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
    pendingText.append(text.replace("\r\n", NEWLINE).replace('\r', '\n'));
    int newline;
    while ((newline = pendingText.indexOf(NEWLINE)) >= 0) {
      String line = pendingText.substring(0, newline);
      pendingText.delete(0, newline + 1);
      renderTextLine(line);
    }
  }

  private void flushPending() {
    if (pendingText.isEmpty()) {
      return;
    }
    String remainder = pendingText.toString();
    pendingText.setLength(0);
    renderTextLine(remainder);
  }

  private void renderTextLine(String line) {
    String rendered =
        renderMode == TerminalRenderMode.TTY_RICH
            ? AnsiMarkdownFormatter.formatTty(line)
            : AnsiMarkdownFormatter.formatPlain(line);
    if (!rendered.isEmpty()) {
      line(rendered);
    }
  }

  private void renderToolStarted(RunEvent event) {
    String toolName = asString(event.payload().get("toolName"));
    String preview = asString(event.payload().get("argumentPreview"));
    StringBuilder message = new StringBuilder("[工具] ").append(toolName).append(" 执行中...");
    if (viewMode.get() == TerminalViewMode.DETAIL && preview != null && !preview.isBlank()) {
      message.append(" (").append(preview).append(')');
    }
    line(renderMode == TerminalRenderMode.TTY_RICH ? YELLOW + message + RESET : message.toString());
  }

  private void renderToolFinished(RunEvent event) {
    String toolName = asString(event.payload().get("toolName"));
    boolean success = Boolean.TRUE.equals(event.payload().get("success"));
    String duration = asString(event.payload().get("durationMs"));
    String summary = asString(event.payload().get("summary"));
    StringBuilder message =
        new StringBuilder("[工具] ")
            .append(toolName)
            .append(success ? " 成功" : " 失败")
            .append(" (")
            .append(duration == null ? "0" : duration)
            .append("ms)");
    if (viewMode.get() == TerminalViewMode.DETAIL && summary != null && !summary.isBlank()) {
      message.append(": ").append(summary);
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
