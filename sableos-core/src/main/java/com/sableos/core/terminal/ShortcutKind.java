package com.sableos.core.terminal;

/** 快捷命令种类（026）。 */
public enum ShortcutKind {
  /** CLI 内建控制命令。 */
  BUILTIN,
  /** 展开为对话提示词的自定义命令。 */
  CUSTOM_PROMPT,
  /** 指向受控工具的自定义命令，仍经引擎与 021 授权执行。 */
  CUSTOM_TOOL
}
