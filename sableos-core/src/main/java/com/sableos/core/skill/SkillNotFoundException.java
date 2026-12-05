package com.sableos.core.skill;

/** 404 — 目标 Skill 未登记（028）。删除 / 详情入口在授权通过后仍需确认登记存在。 */
public final class SkillNotFoundException extends RuntimeException {

  private final String skillName;

  public SkillNotFoundException(String skillName) {
    super("Skill 不存在: " + skillName);
    this.skillName = skillName;
  }

  public String skillName() {
    return skillName;
  }
}
