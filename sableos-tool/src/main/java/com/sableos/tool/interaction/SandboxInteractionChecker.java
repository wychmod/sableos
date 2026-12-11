package com.sableos.tool.interaction;

import com.fasterxml.jackson.databind.JsonNode;
import com.sableos.core.interaction.InteractionSandboxChecker;
import com.sableos.core.interaction.ResolvedTarget;
import com.sableos.core.notify.NotifyChannelStore;
import com.sableos.core.notify.NotifyChannelView;
import com.sableos.tool.sandbox.ActionType;
import com.sableos.tool.sandbox.Sandbox;
import com.sableos.tool.sandbox.SandboxAction;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Set;

/** 批准动作执行前的沙箱预检：用与正式执行相同的白名单校验人工批准的目标。 */
@SuppressFBWarnings(
    value = "EI_EXPOSE_REP2",
    justification = "确认误报：Sandbox 与 NotifyChannelStore 均为注入的共享协作者，本类不返回它们。")
public final class SandboxInteractionChecker implements InteractionSandboxChecker {

  private static final String DEFAULT_CHANNEL = "default";
  private static final String NOTIFY_TOOL = "notify";
  private static final String SHELL_TOOL = "shell";
  private static final String SHELL_EXEC_TOOL = "shell_exec";
  private static final Set<String> HTTP_TOOLS = Set.of("http_get", "http_post", "web_fetch");
  private static final Set<String> FILE_TOOLS = Set.of("write_file", "edit_file", "multi_edit");

  private final Sandbox sandbox;
  private final NotifyChannelStore channelStore;

  public SandboxInteractionChecker(Sandbox sandbox, NotifyChannelStore channelStore) {
    this.sandbox = sandbox;
    this.channelStore = channelStore;
  }

  @Override
  public void verifyBeforeDispatch(
      String toolName, String rawArgumentsJson, ResolvedTarget resolvedTarget) {
    JsonNode args = TargetResolverSupport.parse(rawArgumentsJson);
    if (HTTP_TOOLS.contains(toolName)) {
      enforce(ActionType.HTTP_REQUEST, TargetResolverSupport.text(args, "url"));
      return;
    }
    if (NOTIFY_TOOL.equals(toolName)) {
      enforce(ActionType.HTTP_REQUEST, notifyUrl(TargetResolverSupport.text(args, "channel")));
      return;
    }
    if (FILE_TOOLS.contains(toolName)) {
      enforce(ActionType.FILE_WRITE, TargetResolverSupport.text(args, "path"));
      return;
    }
    if (SHELL_TOOL.equals(toolName) || SHELL_EXEC_TOOL.equals(toolName)) {
      String executable = TargetResolverSupport.text(args, "executable");
      if (executable == null) {
        executable = TargetResolverSupport.text(args, "command");
      }
      if (executable == null || executable.isBlank()) {
        throw new com.sableos.tool.sandbox.SandboxViolationException("审批动作缺少可校验目标");
      }
      // 043：把结构化参数一并交给沙箱，批准路径也要过参数策略——否则「人工批准」会变成绕过参数级授权的通道。
      sandbox.enforce(
          new SandboxAction(
              ActionType.SHELL_COMMAND, executable, TargetResolverSupport.list(args, "arguments")));
    }
  }

  private String notifyUrl(String channel) {
    if (channel == null || channel.isBlank() || DEFAULT_CHANNEL.equals(channel)) {
      return channelStore.list().stream().findFirst().map(NotifyChannelView::url).orElse(null);
    }
    return channelStore.find(channel).map(NotifyChannelView::url).orElse(null);
  }

  private void enforce(ActionType type, String target) {
    if (target == null || target.isBlank()) {
      throw new com.sableos.tool.sandbox.SandboxViolationException("审批动作缺少可校验目标");
    }
    sandbox.enforce(new SandboxAction(type, target));
  }
}
