package com.sableos.core.skill;

/**
 * 按需读取到的已绑定 Skill 正文（028）。
 *
 * @param agentName 当前 Agent
 * @param skillName Skill 名
 * @param description frontmatter description
 * @param bodyMarkdown 剥离 frontmatter 后的正文
 * @param resolvedSkillDir 解析后的真实目录（脱敏展示用）
 */
public record BoundSkillContent(
    String agentName,
    String skillName,
    String description,
    String bodyMarkdown,
    String resolvedSkillDir) {}
