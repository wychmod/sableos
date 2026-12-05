package com.sableos.core.skill;

/** 409 — 同名同版本重复导入（028）。message 点名 {@code name@version}。 */
public final class SkillDuplicateVersionException extends RuntimeException {

  public SkillDuplicateVersionException(String skillName, String version) {
    super("Skill 版本已存在: " + skillName + "@" + version);
  }
}
