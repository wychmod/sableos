package com.sableos.core.skill;

import java.util.List;

/**
 * Skill 包静态校验报告（028）。生成过程全程零脚本执行。
 *
 * @param valid 是否通过
 * @param skillName 解析出的 Skill 名（可空）
 * @param version 版本
 * @param sha256 规范化内容 SHA-256
 * @param totalBytes 解压后总字节数
 * @param fileCount 文件数
 * @param scriptPaths 静态识别出的脚本路径清单（仅登记，绝不执行）
 * @param issues 问题清单
 */
public record SkillValidationReport(
    boolean valid,
    String skillName,
    String version,
    String sha256,
    long totalBytes,
    int fileCount,
    List<String> scriptPaths,
    List<SkillValidationIssue> issues) {

  public SkillValidationReport {
    scriptPaths = (scriptPaths == null) ? List.of() : List.copyOf(scriptPaths);
    issues = (issues == null) ? List.of() : List.copyOf(issues);
  }
}
