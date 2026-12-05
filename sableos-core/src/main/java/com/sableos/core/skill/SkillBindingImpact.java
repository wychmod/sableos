package com.sableos.core.skill;

import java.util.List;

/**
 * Skill 绑定影响分析（028）：实时扫描 {@code .sableos/agents/*}{@code /skills/} 受控相对软链接得到。
 *
 * @param skillName Skill 名
 * @param currentVersion 当前 {@code ACTIVE} 版本（首次导入为 null）
 * @param boundAgents 有效绑定的 Agent（字典序）
 * @param hasBrokenLinks 是否存在指向该 Skill 名但已断裂的软链
 * @param brokenLinkAgents 持有断链的 Agent（字典序）
 */
public record SkillBindingImpact(
    String skillName,
    String currentVersion,
    List<String> boundAgents,
    boolean hasBrokenLinks,
    List<String> brokenLinkAgents) {

  public SkillBindingImpact {
    boundAgents = (boundAgents == null) ? List.of() : List.copyOf(boundAgents);
    brokenLinkAgents = (brokenLinkAgents == null) ? List.of() : List.copyOf(brokenLinkAgents);
  }
}
