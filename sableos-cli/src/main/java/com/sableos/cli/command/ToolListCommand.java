package com.sableos.cli.command;

import picocli.CommandLine.Command;

/**
 * 轻命令：列出内置工具面。不起 Spring、秒回。
 *
 * <p>输出静态内置清单（28 个，与 {@code ToolConfiguration} 装配期登记一致）；运行期实时清单（含 MCP 连接结果）由运行期引擎持有， 归第 26 节 Web
 * 管理台——轻命令不启动 Spring、无法枚举运行期工具表，故此处只列静态内置面，如实标注、不造假数据。
 */
@Command(
    name = "tool",
    description = "Tool 相关操作",
    mixinStandardHelpOptions = true,
    subcommands = ToolListCommand.ListCommand.class)
public class ToolListCommand implements Runnable {

  @Override
  public void run() {
    new picocli.CommandLine(this).usage(System.out);
  }

  @Command(name = "list", description = "列出已注册工具", mixinStandardHelpOptions = true)
  static class ListCommand implements Runnable {

    /**
     * 静态内置工具面（名称 + 一行简述），与 {@code ToolConfiguration} 装配期登记**逐项一致**。
     *
     * <p>050 起补齐 021–050 期间新增但漏登记的工具：此前本表停在 15 项（第 20 节口径），CLI 输出与真实注册表长期不一致。全量清单由 {@code
     * ToolBeanScanStartupTest.BUILTIN_TOOLS} 与 {@code ToolAuditArgumentMinimizerTest}
     * 双份钉住，本表只做人工可读的静态镜像。
     */
    private static final String[][] BUILTIN_TOOLS = {
      {"read_file", "读取文本文件的指定行范围，返回带行号的内容"},
      {"write_file", "把内容写入指定路径的文件（覆盖写）"},
      {"list_dir", "列出指定目录下的文件和子目录名"},
      {"shell", "执行白名单内的可执行文件（argv 直传）：返回 exitCode / stdout / stderr / 终止状态"},
      {"http_get", "发起一个 HTTP GET 请求，返回响应体"},
      {"http_post", "发起一个 HTTP POST 请求（JSON body），返回响应体"},
      {"edit_file", "把文件中一段唯一出现的旧文本替换为新文本（局部编辑）"},
      {"multi_edit", "在一个文件内按顺序应用多处精确替换，全部成功才写入"},
      {"grep", "在指定路径下按正则搜索文件内容，返回 文件:行号:内容"},
      {"glob", "在指定目录下按 glob 通配（如 **/*.java）查找文件路径"},
      {"ask_user", "向当前用户提问并等待回答（无人值守渠道明确报不支持）"},
      {"web_search", "用搜索引擎检索网页，返回标题、链接和摘要列表"},
      {"web_fetch", "抓取网页并返回正文（HTML 转 Markdown），用于阅读搜索结果"},
      {"notify", "向已注册的通知渠道推送一条消息"},
      {"todo_write", "创建或更新当前会话的任务清单（每次传全量列表）"},
      {"read_todos", "读取当前会话的任务清单快照"},
      {"team_task_list", "列出共享团队任务"},
      {"team_task_create", "创建共享团队任务"},
      {"team_task_claim", "认领共享团队任务"},
      {"team_task_update", "更新共享团队任务状态"},
      {"read_tool_result", "按引用 ID 读取被预算压缩的大工具结果原文"},
      {"discover_tools", "按名称或描述检索已授权工具目录"},
      {"delegate_task", "向受控子 Agent 派发只读工单"},
      {"query_work_order", "查询工单状态"},
      {"load_skill_body", "读取当前 Agent 已绑定 Skill 的说明正文"},
      {"load_skill_resource", "读取当前 Agent 已绑定 Skill 包内的文本参考资料"},
      {"save_memory", "写入长期记忆"},
      {"recall_memory", "按关键词召回长期记忆"},
    };

    @Override
    public void run() {
      System.out.println("内置工具（" + BUILTIN_TOOLS.length + " 个）：");
      for (String[] tool : BUILTIN_TOOLS) {
        System.out.printf("  %-12s %s%n", tool[0], tool[1]);
      }
      System.out.println();
      System.out.println("（运行期实时清单含 MCP 连接结果，归第 26 节 Web 管理台；");
      System.out.println("  轻命令不启动 Spring，故此处只列静态内置面。）");
    }
  }
}
