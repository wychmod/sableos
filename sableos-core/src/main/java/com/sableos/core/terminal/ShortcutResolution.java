package com.sableos.core.terminal;

import com.sableos.core.tool.ToolAuthorizationDecision;

/**
 * 快捷命令执行前裁决结果（026）。
 *
 * @param allowed 是否允许执行
 * @param command 对应命令；未登记时为 null
 * @param deniedToolName 首个被拒工具名
 * @param denialDecision 021 授权拒绝详情
 * @param message 可读拒绝原因
 */
public record ShortcutResolution(
    boolean allowed,
    TerminalShortcutCommand command,
    String deniedToolName,
    ToolAuthorizationDecision denialDecision,
    String message) {

  public static ShortcutResolution allow(TerminalShortcutCommand command) {
    return new ShortcutResolution(true, command, null, null, null);
  }

  public static ShortcutResolution deny(
      TerminalShortcutCommand command,
      String deniedToolName,
      ToolAuthorizationDecision decision,
      String message) {
    return new ShortcutResolution(false, command, deniedToolName, decision, message);
  }
}
