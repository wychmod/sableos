package com.sableos.core.skill;

/**
 * 一次导入的结果（028）。
 *
 * @param registeredPackage 登记后的生效包
 * @param validationReport 校验报告
 * @param bindingImpact 绑定影响
 * @param upgraded 是否为升级（同名已有生效版本）
 * @param previousVersion 升级前版本（非升级为 null）
 */
public record SkillImportResult(
    SkillPackage registeredPackage,
    SkillValidationReport validationReport,
    SkillBindingImpact bindingImpact,
    boolean upgraded,
    String previousVersion) {}
