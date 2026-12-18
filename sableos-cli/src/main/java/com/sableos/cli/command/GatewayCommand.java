package com.sableos.cli.command;

import com.sableos.cli.SableOsRuntime;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import picocli.CommandLine.Command;

/** 复用 serve 的 Web 上下文。企业 IM 入站适配器仍在规划中。 */
@Command(name = "gateway", description = "启动 Web 和定时调度（IM 入站预留）", mixinStandardHelpOptions = true)
public class GatewayCommand implements Runnable {

  @Override
  public void run() {
    ConfigurableApplicationContext context =
        new SpringApplicationBuilder(SableOsRuntime.class).web(WebApplicationType.SERVLET).run();
    ServeCommand.startScheduler(context);
    System.out.println("Web 服务与定时调度已启动。当前版本不含 IM 入站渠道，按 Ctrl-C 退出。");
    ServeCommand.keepAlive();
  }
}
