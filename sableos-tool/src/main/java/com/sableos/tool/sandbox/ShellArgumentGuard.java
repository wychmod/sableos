package com.sableos.tool.sandbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.tool.ToolPreExecutionGuard;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * {@link ToolPreExecutionGuard} 的 shell 实现（043）：从工具入参取出 {@code executable} 与结构化 {@code arguments}，
 * 交给 {@link ShellArgumentPolicy} 判定。
 *
 * <p><b>为什么只认 shell 类工具名</b>：参数策略的语义（首 token 是子命令、选项白名单）是 Shell argv 专属；其它工具
 * （文件、HTTP、MCP）没有这个概念，交给它们只会产生误判。工具名集合与 022 的 {@code ShellTargetVersionResolver} 同口径（{@code shell}
 * / {@code shell_exec}）。
 *
 * <p><b>失败原因带原因码</b>：{@code [DENIED:ARGUMENT_POLICY]} 前缀让运维与既有 {@code [DENIED:...]} 家族 （{@code
 * HOOK_PRE_TOOL} / {@code CANCELLED} / {@code TIMED_OUT}）一致，可直接 grep；其后紧跟 {@link
 * ShellArgumentPolicy#REASON_PREFIX} 起始的人话原因。
 *
 * <p><b>入参非法不放行也不误拒</b>：参数 JSON 无法解析时返回 allow——真正的入参校验是 037 的 {@code ToolArgumentValidator}
 * 与工具自身的失败路径，守卫不该成为第二条入参校验入口；它能拿到的只有能理解的形态。 同理，缺 {@code executable} 时交回工具处理（工具会以程序白名单拒绝）。
 */
public final class ShellArgumentGuard implements ToolPreExecutionGuard {

  /** 拒绝原因码：与既有 {@code [DENIED:<reason>]} 家族同形。 */
  public static final String REASON_CODE = "[DENIED:ARGUMENT_POLICY]";

  private static final Set<String> SHELL_TOOLS = Set.of("shell", "shell_exec");
  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final ShellArgumentPolicy policy;

  public ShellArgumentGuard(ShellArgumentPolicy policy) {
    this.policy = (policy == null) ? ShellArgumentPolicy.EMPTY : policy;
  }

  @Override
  public Decision check(String toolName, String argumentsJson) {
    if (toolName == null || !SHELL_TOOLS.contains(toolName)) {
      return Decision.allow();
    }
    JsonNode args = parse(argumentsJson);
    if (args == null) {
      return Decision.allow();
    }
    String executable = text(args, "executable");
    if (executable == null || executable.isBlank()) {
      // 与 022 的 ShellTargetVersionResolver 一致：旧形态用 command 承载可执行文件。
      executable = text(args, "command");
    }
    if (executable == null || executable.isBlank()) {
      return Decision.allow();
    }
    // 与 WhitelistSandbox.checkShellCommand 完全同源：都按"首 token"取策略键，两处的结论才对得上。
    ShellArgumentPolicy.Decision decision = policy.check(firstToken(executable), argumentsOf(args));
    if (decision.allowed()) {
      return Decision.allow();
    }
    return Decision.deny(REASON_CODE + " " + decision.reason());
  }

  /**
   * 取可执行文件的首个空白分隔 token，与 {@code WhitelistSandbox.checkShellCommand} 的取法逐字一致。
   *
   * <p>为什么必须有这一步：守卫在工具执行前跑、沙箱在工具执行时跑，两者读的是同一份策略。若守卫用原样字段、沙箱用首 token， 带参数形式的 {@code executable}（如
   * {@code "git status"}）会在两层得出相反结论——一层拒绝一层放行，运维无法解释。
   */
  private static String firstToken(String executable) {
    return executable.strip().split("\\s+")[0];
  }

  private static JsonNode parse(String argumentsJson) {
    if (argumentsJson == null || argumentsJson.isBlank()) {
      return MAPPER.createObjectNode();
    }
    try {
      return MAPPER.readTree(argumentsJson);
    } catch (JsonProcessingException e) {
      return null;
    }
  }

  private static String text(JsonNode node, String field) {
    JsonNode value = node.path(field);
    return value.isTextual() ? value.asText() : null;
  }

  /** 结构化 argv；非数组或含非标量元素时按原样取文本，交由策略判「未获准」。 */
  private static List<String> argumentsOf(JsonNode node) {
    JsonNode value = node.path("arguments");
    if (!value.isArray()) {
      return List.of();
    }
    List<String> argv = new ArrayList<>(value.size());
    for (JsonNode item : value) {
      argv.add(item.asText());
    }
    return argv;
  }
}
