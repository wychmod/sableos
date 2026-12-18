package com.sableos.cli.command;

import com.sableos.channel.cli.CliChannel;
import com.sableos.channel.cli.CliChatOptions;
import com.sableos.cli.SableOsRuntime;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.terminal.TerminalInputArbiter;
import com.sableos.core.terminal.TerminalRenderMode;
import java.util.List;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParameterException;
import picocli.CommandLine.Spec;

/**
 * 重命令：自启动完整运行时后进入交互对话（课件骨架 + oryxos {@code ChatCommand} 同构）。
 *
 * <p>轻/重分流标准：要调模型/跑引擎才起 Spring。chat 是终端对话、不占 HTTP 端口（{@code WebApplicationType.NONE}），banner
 * 关掉保持界面干净。 CLI 只是入口——真正的读—转交—打印在 {@link CliChannel}，Agent 智能在引擎里。
 */
@Command(name = "chat", description = "在终端里和 Agent 交互式对话", mixinStandardHelpOptions = true)
public class ChatCommand implements Runnable {

  @Spec private CommandSpec spec;

  @Option(names = "--profile", defaultValue = "default", description = "使用的 Agent（Profile 名）")
  String profileName;

  @Option(names = "--new", description = "新开一轮，不接着原来的粘性会话")
  boolean startNew;

  @Option(names = "--session", description = "继续指定的会话标识；不存在则退出，不新建")
  String sessionId;

  @Option(names = "--select", description = "启动时进入交互式会话选择")
  boolean select;

  @Option(names = "--filter-agent", description = "会话选择的初始 Agent 筛选")
  String filterAgent;

  @Option(names = "--filter-status", description = "会话选择的初始状态筛选（active / archived）")
  String filterStatus;

  @Option(names = "--filter-keyword", description = "会话选择的初始关键词筛选")
  String filterKeyword;

  @Option(names = "--plain", description = "强制纯文本输出，不输出任何 ANSI 转义")
  boolean plain;

  @Option(names = "--skill", split = ",", description = "本轮点名的已绑定 Skill（可重复或用逗号分隔；只对启动后第一轮输入生效）")
  List<String> skills = List.of();

  @Override
  public void run() {
    boolean conflictingTarget = startNew || sessionId != null;
    if (select && conflictingTarget) {
      System.err.println("--select 不能与 --new 或 --session 同时使用。");
      return;
    }
    if (select && skills != null && !skills.isEmpty()) {
      System.err.println("--skill 不能与 --select 同时使用（请直接指定 --profile 或 --session）。");
      return;
    }
    TerminalRenderMode renderMode = plain ? TerminalRenderMode.PLAIN : TerminalRenderMode.detect();
    CliChatOptions options =
        new CliChatOptions(
            profileName,
            currentUser(),
            startNew,
            sessionId,
            select,
            filterAgent,
            filterStatus,
            filterKeyword,
            renderMode,
            CliChatOptions.DEFAULT_PAGE_SIZE,
            skills == null ? List.of() : skills);
    try (ConfigurableApplicationContext context =
        new SpringApplicationBuilder(SableOsRuntime.class)
            .web(WebApplicationType.NONE)
            .bannerMode(Banner.Mode.OFF)
            .run()) {
      // --session 与 --select 由实际选中的会话决定 Agent，不能校验默认名。
      if (!select
          && sessionId == null
          && !context.getBean(ProfileRegistry.class).exists(profileName)) {
        throw new ParameterException(
            spec.commandLine(),
            "Agent 未注册。请检查 --profile、.sableos/agents/<name>/AGENT.md 和 Provider 配置。");
      }
      context
          .getBean(CliChannel.class)
          .run(options, context.getBean(TerminalInputArbiter.class), System.out);
    }
  }

  /** 核心阶段无认证体系，"当前用户"取运行环境的系统用户名（对齐 oryxos）。 */
  static String currentUser() {
    return System.getProperty("user.name", "unknown");
  }
}
