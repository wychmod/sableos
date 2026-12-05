package com.sableos.web.api.dto;

import java.util.Map;

/**
 * 结构化文件映射导入请求（028）。
 *
 * @param name 期望 Skill 名（可空，非空时须与 SKILL.md 一致）
 * @param version 版本
 * @param sourceRef 可核查来源标识
 * @param files 相对路径 → 文件内容（文本形式，按 UTF-8 编码）
 */
public record SkillImportJsonRequest(
    String name, String version, String sourceRef, Map<String, String> files) {

  public SkillImportJsonRequest {
    files = (files == null) ? Map.of() : Map.copyOf(files);
  }
}
