package com.sableos.core.artifact;

/** 读取端看到的可用性（契约 §1、数据模型 §3）。 */
public enum ArtifactAvailability {

  /** 可读取（生产端原有权限仍需成立）。 */
  AVAILABLE,

  /** 已提交删除资格，新读取与回退必须拒绝。 */
  CLEANUP_IN_PROGRESS,

  /** 已确认缺失，按过期状态回查原始记录。 */
  EXPIRED,

  /** 无法确认对象身份或未登记，拒绝读取。 */
  UNAVAILABLE
}
