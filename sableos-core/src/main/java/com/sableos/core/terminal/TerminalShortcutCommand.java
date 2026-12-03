package com.sableos.core.terminal;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 终端快捷命令（026）。
 *
 * @param name 命令名（不含前导 {@code /}）
 * @param description 人类可读说明
 * @param kind 命令种类
 * @param promptTemplate {@code CUSTOM_PROMPT} 的模板，支持 {@code {args}} / {@code {files}}
 * @param targetTool {@code CUSTOM_TOOL} 指向的工具名
 * @param requiredTools 执行所需工具集合
 * @param defaultArgs 默认参数模板
 * @param enabled 是否启用
 */
public record TerminalShortcutCommand(
    String name,
    String description,
    ShortcutKind kind,
    String promptTemplate,
    String targetTool,
    Set<String> requiredTools,
    Map<String, Object> defaultArgs,
    boolean enabled) {

  public static final Pattern NAME_PATTERN = Pattern.compile("^[a-z][a-z0-9_-]{0,31}$");
  private static final int DESCRIPTION_MAX = 120;
  private static final int PROMPT_MAX = 4096;

  public TerminalShortcutCommand {
    if (name == null || !NAME_PATTERN.matcher(name).matches()) {
      throw new IllegalArgumentException("非法快捷命令名");
    }
    if (description == null || description.isBlank() || description.length() > DESCRIPTION_MAX) {
      throw new IllegalArgumentException("快捷命令说明长度必须在 1 到 120 之间");
    }
    if (kind == null) {
      throw new IllegalArgumentException("快捷命令种类不能为空");
    }
    boolean promptMissing =
        promptTemplate == null || promptTemplate.isBlank() || promptTemplate.length() > PROMPT_MAX;
    if (kind == ShortcutKind.CUSTOM_PROMPT && promptMissing) {
      throw new IllegalArgumentException("自定义提示命令必须提供有效模板");
    }
    boolean targetMissing = targetTool == null || targetTool.isBlank();
    if (kind == ShortcutKind.CUSTOM_TOOL && targetMissing) {
      throw new IllegalArgumentException("自定义工具命令必须提供目标工具");
    }
    Set<String> normalized = new LinkedHashSet<>();
    if (requiredTools != null) {
      for (String tool : requiredTools) {
        if (tool != null && !tool.isBlank()) {
          normalized.add(tool);
        }
      }
    }
    if (kind == ShortcutKind.CUSTOM_TOOL && targetTool != null && !targetTool.isBlank()) {
      normalized.add(targetTool);
    }
    // 内联 Set.copyOf：SpotBugs 经 helper 间接调用无法识别不可变包装（同 Profile 的既有约定）。
    requiredTools = Set.copyOf(normalized);
    defaultArgs = (defaultArgs == null) ? Map.of() : Map.copyOf(defaultArgs);
  }

  /** 内建命令工厂。 */
  public static TerminalShortcutCommand builtin(String name, String description) {
    return new TerminalShortcutCommand(
        name, description, ShortcutKind.BUILTIN, null, null, Set.of(), Map.of(), true);
  }
}
