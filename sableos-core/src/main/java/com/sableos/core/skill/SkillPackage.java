package com.sableos.core.skill;

import java.time.Instant;

/**
 * 已登记的 Skill 包版本（028）。
 *
 * @param id 主键
 * @param name Skill 名
 * @param version 版本
 * @param sourceType 来源类型
 * @param sourceRef 来源标识（可核查，不含凭据）
 * @param sha256 规范化内容 SHA-256
 * @param description frontmatter description
 * @param totalBytes 包体总字节数
 * @param fileCount 文件数
 * @param status 状态
 * @param validationSummary 校验结论与脚本清单摘要
 * @param importedBy 导入操作者
 * @param importedAt 导入时间
 * @param activatedAt 生效时间（可空）
 * @param updatedAt 更新时间
 */
public record SkillPackage(
    long id,
    String name,
    String version,
    SkillSourceType sourceType,
    String sourceRef,
    String sha256,
    String description,
    long totalBytes,
    int fileCount,
    SkillPackageStatus status,
    String validationSummary,
    String importedBy,
    Instant importedAt,
    Instant activatedAt,
    Instant updatedAt) {}
