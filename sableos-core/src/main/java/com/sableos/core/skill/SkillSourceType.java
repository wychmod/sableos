package com.sableos.core.skill;

/** Skill 包来源类型（028）。 */
public enum SkillSourceType {
  /** 管理员上传的 zip 压缩包。 */
  ZIP_ARCHIVE,
  /** 结构化文件映射（JSON 导入 / 测试夹具）。 */
  DIRECTORY_SNAPSHOT,
  /** 本地路径。 */
  LOCAL_PATH
}
