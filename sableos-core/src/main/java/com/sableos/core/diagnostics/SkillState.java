package com.sableos.core.diagnostics;

/** Skill 绑定的可用状态（031）：有效绑定唯一来源仍是 Agent 的受控相对软链接。 */
public enum SkillState {
  /** 绑定可解析，{@code SKILL.md} 与元信息都可用。 */
  EFFECTIVE,
  /** 绑定目标缺失或缺少说明文件。 */
  MISSING,
  /** 绑定越界、元信息格式异常或目录结构非法。 */
  INVALID,
  /** 因 I/O 或权限无法确认绑定状态。 */
  UNKNOWN
}
