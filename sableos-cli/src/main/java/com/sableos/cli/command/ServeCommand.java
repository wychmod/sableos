package com.sableos.cli.command;

import com.sableos.cli.SableOsRuntime;
import com.sableos.core.scheduler.AgentScheduler;
import java.util.concurrent.CountDownLatch;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import picocli.CommandLine.Command;

/** 与 gateway 共享 Web 上下文，启动 REST、SSE、管理台和定时任务。 */
@Command(name = "serve", description = "启动 HTTP 服务，供业务系统调用", mixinStandardHelpOptions = true)
public class ServeCommand implements Runnable {

  @Override
  public void run() {
    ConfigurableApplicationContext context =
        new SpringApplicationBuilder(SableOsRuntime.class).web(WebApplicationType.SERVLET).run();
    startScheduler(context);
    System.out.println("Web 服务与定时调度已启动。管理台路径 /admin/，按 Ctrl-C 退出。");
    keepAlive();
  }

  /**
   * 定时任务随 {@code serve} / {@code gateway} 常驻调度（技术方案 §8.6）。
   *
   * <p>由子命令显式调用而非 Bean 自注册：三种模式共用同一装配根，Bean 自注册会让 {@code chat} 也跑起定时任务。
   */
  static void startScheduler(ConfigurableApplicationContext context) {
    context.getBean(AgentScheduler.class).registerAll();
  }

  /**
   * 常驻直到进程被终止（Ctrl-C），对齐 oryxos {@code ServeCommand.keepAlive()}。
   *
   * <p>必须显式阻塞：{@code SableOsCli.main} 末尾是 {@code System.exit(new
   * CommandLine(...).execute(args))}，{@code run()} 返回后整机即退（实测上下文启动完成后约 50ms 就走到
   * GracefulShutdown）——Tomcat 的非守护线程顶不住一次 {@code System.exit}。阻塞后由 Spring 注册的关闭钩子接管：Ctrl-C
   * 触发钩子、上下文优雅关闭、进程退出。
   */
  static void keepAlive() {
    try {
      new CountDownLatch(1).await();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
