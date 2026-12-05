package com.sableos.web.api.dto;

import com.sableos.core.skill.SkillImportResult;
import com.sableos.core.skill.SkillPackage;
import com.sableos.core.skill.SkillValidationIssue;
import java.time.Instant;
import java.util.List;

/** Skill 导入响应（028）。 */
public record SkillImportResponse(
    SkillPackageView packageView,
    SkillValidationView validation,
    SkillBindingImpactResponse bindingImpact,
    boolean upgraded,
    String previousVersion) {

  /** 由领域结果转换。 */
  public static SkillImportResponse from(SkillImportResult result) {
    return new SkillImportResponse(
        SkillPackageView.from(result.registeredPackage()),
        SkillValidationView.from(
            result.validationReport().valid(),
            result.validationReport().scriptPaths(),
            result.validationReport().issues()),
        SkillBindingImpactResponse.from(result.bindingImpact()),
        result.upgraded(),
        result.previousVersion());
  }

  /** Skill 包视图。 */
  public record SkillPackageView(
      String name,
      String version,
      String sourceType,
      String sourceRef,
      String sha256,
      String description,
      long totalBytes,
      int fileCount,
      String status,
      String importedBy,
      Instant importedAt,
      Instant activatedAt) {

    public static SkillPackageView from(SkillPackage pkg) {
      return new SkillPackageView(
          pkg.name(),
          pkg.version(),
          pkg.sourceType() == null ? null : pkg.sourceType().name(),
          pkg.sourceRef(),
          pkg.sha256(),
          pkg.description(),
          pkg.totalBytes(),
          pkg.fileCount(),
          pkg.status() == null ? null : pkg.status().name(),
          pkg.importedBy(),
          pkg.importedAt(),
          pkg.activatedAt());
    }
  }

  /** 校验视图（只含问题码与相对路径）。 */
  public record SkillValidationView(
      boolean valid, List<String> scriptPaths, List<IssueView> issues) {

    public SkillValidationView {
      scriptPaths = (scriptPaths == null) ? List.of() : List.copyOf(scriptPaths);
      issues = (issues == null) ? List.of() : List.copyOf(issues);
    }

    public static SkillValidationView from(
        boolean valid, List<String> scriptPaths, List<SkillValidationIssue> issues) {
      return new SkillValidationView(
          valid,
          scriptPaths == null ? List.of() : List.copyOf(scriptPaths),
          issues == null ? List.of() : issues.stream().map(IssueView::from).toList());
    }

    /** 单条问题。 */
    public record IssueView(String code, String path, String message) {

      public static IssueView from(SkillValidationIssue issue) {
        return new IssueView(issue.code(), issue.path(), issue.message());
      }
    }
  }
}
