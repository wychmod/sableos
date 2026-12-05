package com.sableos.core.diagnostics;

/**
 * Skill 绑定的只读投影（031）。
 *
 * @param name 展示名；目录级问题时为 {@code null}
 * @param source 逻辑来源别名，绝不包含软链接目标真实路径
 * @param state 绑定状态
 * @param issueCode 固定问题码；有效绑定为 {@code null}
 * @param summary 固定中文摘要
 */
public record SkillView(
    String name, String source, SkillState state, String issueCode, String summary) {}
