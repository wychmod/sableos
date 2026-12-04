package com.sableos.tool.interaction;

import com.sableos.core.terminal.InputRole;
import com.sableos.core.terminal.TerminalInputArbiter;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;

/**
 * 终端档交互实现：把问题打到终端、读用户输入的一行。
 *
 * <p>读行与 chat 循环共用同一 stdin。026 起可注入共享 {@link TerminalInputArbiter}：对话循环、会话选择器与 {@code ask_user}
 * 共用唯一读端，答案只会被本次提问消费一次。
 */
public class ConsoleUserInteraction implements UserInteraction {

  private final BufferedReader in;
  private final PrintStream out;
  private final TerminalInputArbiter arbiter;

  public ConsoleUserInteraction() {
    this(System.in, System.out, Charset.defaultCharset());
  }

  /** 注入构造（测试用）：按指定 charset 解输入流；生产默认构造跟 JVM 默认 charset（Windows 上多为 GBK）。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：PrintStream 是构造注入的协作者（依赖注入本就必须持有其引用），并非把可变内部表示暴露出去"
              + "（本类无返回 out 的 getter，ask 只在方法栈内使用）。撤销条件：一旦新增暴露 out 的 getter，须重新评估并移除本抑制。")
  public ConsoleUserInteraction(InputStream in, PrintStream out, Charset charset) {
    this.in = new BufferedReader(new InputStreamReader(in, charset));
    this.out = out;
    this.arbiter = null;
  }

  /** 共享单读端构造（026）：{@code ask_user} 与对话循环使用同一仲裁器。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：TerminalInputArbiter 与 PrintStream 是构造注入的协作者，本类不返回它们；"
              + "共享唯一读端正是 026 消除输入争抢的设计目标。")
  public ConsoleUserInteraction(TerminalInputArbiter arbiter, PrintStream out) {
    this.in = null;
    this.out = out;
    this.arbiter = arbiter;
  }

  @Override
  public String ask(String question) {
    if (arbiter != null) {
      String answer = arbiter.readLine(InputRole.ASK_USER, "[Agent 提问] " + question + "\n> ");
      if (answer == null) {
        throw new IllegalStateException("输入流已结束，无法获取用户回答");
      }
      return answer;
    }
    out.println("[Agent 提问] " + question);
    out.print("> ");
    try {
      String line = in.readLine();
      if (line == null) {
        throw new IllegalStateException("输入流已结束，无法获取用户回答");
      }
      return line;
    } catch (IOException e) {
      throw new UncheckedIOException("读取用户回答失败", e);
    }
  }

  @Override
  public String askStructured(com.sableos.core.interaction.InteractionQuestionPayload payload) {
    if (payload == null || payload.options().isEmpty()) {
      return ask(payload == null ? "" : payload.prompt());
    }
    StringBuilder text = new StringBuilder(payload.prompt());
    for (int i = 0; i < payload.options().size(); i++) {
      text.append('\n').append(i + 1).append(") ").append(payload.options().get(i));
    }
    text.append("\n请输入编号或直接回答");
    String answer = ask(text.toString());
    try {
      int index = Integer.parseInt(answer.trim());
      if (index >= 1 && index <= payload.options().size()) {
        return payload.options().get(index - 1);
      }
    } catch (NumberFormatException ignored) {
      // 非编号输入按自由文本处理
    }
    return answer;
  }
}
