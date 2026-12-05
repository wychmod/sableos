package com.sableos.web.api.dto;

import com.sableos.core.skill.SkillPackageDetail;
import java.util.List;

/** 单个 Skill 详情视图（028）。 */
public record SkillDetailResponse(
    SkillImportResponse.SkillPackageView activePackage,
    List<SkillImportResponse.SkillPackageView> versionHistory,
    SkillBindingImpactResponse bindingImpact) {

  public SkillDetailResponse {
    versionHistory = (versionHistory == null) ? List.of() : List.copyOf(versionHistory);
  }

  public static SkillDetailResponse from(SkillPackageDetail detail) {
    return new SkillDetailResponse(
        detail.activePackage() == null
            ? null
            : SkillImportResponse.SkillPackageView.from(detail.activePackage()),
        detail.versionHistory().stream().map(SkillImportResponse.SkillPackageView::from).toList(),
        SkillBindingImpactResponse.from(detail.bindingImpact()));
  }
}
