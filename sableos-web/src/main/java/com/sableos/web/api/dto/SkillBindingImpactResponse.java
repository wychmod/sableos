package com.sableos.web.api.dto;

import com.sableos.core.skill.SkillBindingImpact;
import java.util.List;

/** Skill 绑定影响视图（028）。 */
public record SkillBindingImpactResponse(
    String skillName,
    String currentVersion,
    List<String> boundAgents,
    boolean hasBrokenLinks,
    List<String> brokenLinkAgents) {

  public SkillBindingImpactResponse {
    boundAgents = (boundAgents == null) ? List.of() : List.copyOf(boundAgents);
    brokenLinkAgents = (brokenLinkAgents == null) ? List.of() : List.copyOf(brokenLinkAgents);
  }

  public static SkillBindingImpactResponse from(SkillBindingImpact impact) {
    return new SkillBindingImpactResponse(
        impact.skillName(),
        impact.currentVersion(),
        impact.boundAgents(),
        impact.hasBrokenLinks(),
        impact.brokenLinkAgents());
  }
}
