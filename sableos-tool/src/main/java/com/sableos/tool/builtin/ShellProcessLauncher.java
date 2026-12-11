package com.sableos.tool.builtin;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * {@link ShellTools} 唯一的进程创建入口（043）：把 {@code ProcessBuilder} 的构造与 {@code start()} 收成一处。
 *
 * <p><b>为什么需要这个缝</b>：验收要求「策略拒绝时 {@code ProcessBuilder.start()} 调用零次」可被直接断言。内联在 {@code
 * ShellTools.shell} 里的 {@code new ProcessBuilder(command).start()} 只能靠静态 mock 观测，而任务明确禁止为它
 * 引入新依赖。抽成一个单方法接口后，测试注入一个计数替身即可；生产实现保持完全相同的构造（同样的 argv、同样的任务工作区目录）。
 *
 * <p><b>生产实现必须保持 argv 直传</b>：不经 Shell、不做字符串拼接——这是 {@code COMMAND_INJECTION} 抑制成立的前提， 也是参数策略能按逐
 * token 判定的事实基础。
 *
 * <p>接口<b>不</b>暴露 {@code ProcessBuilder}，避免调用方绕过它自己再起进程；一次性给的 {@code directory} 覆盖 025 的任务
 * 工作区绑定，{@code null} 表示沿用 JVM 当前工作目录。
 */
@FunctionalInterface
public interface ShellProcessLauncher {

  /**
   * 启动子进程。
   *
   * @param command argv（第一个元素是可执行文件）
   * @param directory 子进程工作目录；{@code null} 表示沿用当前工作目录
   * @return 已启动的进程
   * @throws IOException 启动失败（可执行文件不存在、权限不足等）
   */
  Process start(List<String> command, Path directory) throws IOException;
}
