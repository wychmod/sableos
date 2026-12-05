package com.sableos.core.skill;

/** Skill 包生命周期状态（028）。 */
public enum SkillPackageStatus {
  /** 当前生效版本。 */
  ACTIVE,
  /** 已被同名新版本替代。 */
  SUPERSEDED,
  /** 已移除。 */
  REMOVED,
  /** 导入被拒绝（仅留痕用；正常失败不写表）。 */
  REJECTED
}
