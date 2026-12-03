package com.sableos.tool.interaction;

import com.fasterxml.jackson.databind.JsonNode;
import com.sableos.core.interaction.ResolvedTarget;
import com.sableos.core.interaction.TargetVersionResolver;
import java.util.Optional;
import java.util.Set;

/** Shell 类工具的目标版本：可执行文件 + 参数哈希。 */
public final class ShellTargetVersionResolver implements TargetVersionResolver {

  private static final Set<String> TOOLS = Set.of("shell", "shell_exec");

  @Override
  public boolean supports(String toolName) {
    return TOOLS.contains(toolName);
  }

  @Override
  public Optional<ResolvedTarget> resolve(String toolName, String rawArgumentsJson) {
    JsonNode args = TargetResolverSupport.parse(rawArgumentsJson);
    String executable = TargetResolverSupport.text(args, "executable");
    if (executable == null || executable.isBlank()) {
      executable = TargetResolverSupport.text(args, "command");
    }
    if (executable == null || executable.isBlank()) {
      return Optional.empty();
    }
    String arguments = TargetResolverSupport.listText(args, "arguments");
    String summary = arguments.isBlank() ? executable : executable + " " + arguments;
    return Optional.of(
        new ResolvedTarget(
            toolName,
            executable,
            executable,
            "exec:" + TargetResolverSupport.hash(executable),
            TargetResolverSupport.paramsHash(toolName, rawArgumentsJson),
            summary,
            false));
  }
}
