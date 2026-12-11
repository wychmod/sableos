package com.sableos.tool.builtin;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * 生产启动器（043）：{@code ProcessBuilder} 构造 + 可选工作目录 + {@code start()}。
 *
 * <p>单独成类而不是内联在 {@link ShellTools} 的 lambda 里，是为了让 {@code COMMAND_INJECTION} 的抑制仍落在 <b>唯一</b>真正触碰
 * {@code ProcessBuilder} 的方法上——抑制与风险点同处一行，复审时不会找不到落点。
 *
 * <p>无状态、线程安全，全进程共享一个实例。
 */
public final class ProcessBuilderShellLauncher implements ShellProcessLauncher {

  /** 共享实例（构造后不可变）。 */
  public static final ProcessBuilderShellLauncher INSTANCE = new ProcessBuilderShellLauncher();

  private ProcessBuilderShellLauncher() {}

  @Override
  @SuppressFBWarnings(
      value = "COMMAND_INJECTION",
      justification =
          "确认误报（有缓解）：本类的唯一职责就是执行调用方已经过沙箱与参数策略的程序。缓解有四——"
              + "① ShellTools 在调用本方法之前先 sandbox.enforce(SHELL_COMMAND, executable, arguments)，"
              + "程序未获准即抛异常、本方法根本不会被调用；② 043 的参数策略在同一处再校验获准子命令与参数范围；"
              + "③ argv 以 List 直传 ProcessBuilder，不经 Shell、不做字符串拼接，不存在 shell 元字符注入面；"
              + "④ 执行器层的 ToolPreExecutionGuard 在 tool.execute() 之前兜底，拒绝时进程启动零次。"
              + "撤销条件：一旦本方法改由字符串命令或经 Shell 解释执行，须重新评估并移除本抑制。")
  public Process start(List<String> command, Path directory) throws IOException {
    ProcessBuilder builder = new ProcessBuilder(command);
    if (directory != null) {
      builder.directory(directory.toFile());
    }
    return builder.start();
  }
}
