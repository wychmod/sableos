package com.sableos.core.skill;

import java.util.List;

/**
 * 单个 Skill 的详情（028）。
 *
 * @param activePackage 生效包（无则 null）
 * @param versionHistory 版本历史（按导入时间倒序）
 * @param bindingImpact 绑定影响
 */
public record SkillPackageDetail(
    SkillPackage activePackage,
    List<SkillPackage> versionHistory,
    SkillBindingImpact bindingImpact) {

  public SkillPackageDetail {
    versionHistory = (versionHistory == null) ? List.of() : List.copyOf(versionHistory);
  }
}
