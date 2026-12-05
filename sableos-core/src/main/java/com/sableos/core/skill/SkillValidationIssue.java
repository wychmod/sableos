package com.sableos.core.skill;

/**
 * 一条校验问题（028）。
 *
 * @param code 机器可读原因码（如 {@code PATH_TRAVERSAL}）
 * @param path 包内相对路径（无则空串）
 * @param message 可读说明（不含未净化外部输入）
 */
public record SkillValidationIssue(String code, String path, String message) {}
