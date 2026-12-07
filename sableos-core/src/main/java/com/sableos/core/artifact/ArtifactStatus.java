package com.sableos.core.artifact;

/** 产物登记的治理状态（数据模型 §3）。 */
public enum ArtifactStatus {

  /** 正常登记，可读，可申请删除资格。 */
  ACTIVE,

  /** 已取得独占删除资格，物理删除结果未知；期间新读取与回退一律拒绝。 */
  CLAIMING_DELETE,

  /** 物理对象已确认缺失，终态；原 ID 与删除结果保留可查。 */
  DELETED,

  /** 删除失败或结果存疑；{@code objectState} 决定是否仍可读。 */
  FAILED
}
