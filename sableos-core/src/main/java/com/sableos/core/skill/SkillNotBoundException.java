package com.sableos.core.skill;

/** 运行期拒绝 — 当前 Agent 未通过受控相对软链接绑定该 Skill（028）。 */
public final class SkillNotBoundException extends RuntimeException {

  public SkillNotBoundException(String agentName, String skillName) {
    super("当前 Agent 未绑定该 Skill: agent=" + agentName + " skill=" + skillName);
  }
}
