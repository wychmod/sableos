package com.sableos.core.skill;

/** 400 — Skill 包结构、越界路径、软链逃逸、超体积、缺失 SKILL.md 或 frontmatter 非法（028）。 */
public final class SkillValidationException extends RuntimeException {

  private final transient SkillValidationReport report;

  public SkillValidationException(String message, SkillValidationReport report) {
    super(message);
    this.report = report;
  }

  /** 结构化校验报告（仅问题码与相对路径，不含原始未净化输入）。 */
  public SkillValidationReport report() {
    return report;
  }
}
