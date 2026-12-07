package com.sableos.core.artifact;

/** 有效保护引用的类型（数据模型 §2.2）。 */
public enum ReferenceKind {

  /** 来源运行仍可推进。 */
  ACTIVE_RUN,

  /** 会话正在使用该派生物。 */
  SESSION_USE,

  /** 回退流程持有该快照。 */
  ROLLBACK,

  /** 一次显式读取 / 回查。 */
  READ
}
