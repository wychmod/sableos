package com.sableos.core.artifact;

/** 物理对象的确认结果（数据模型 §3）。 */
public enum ArtifactObjectState {

  /** 已确认原文件完好且身份一致。 */
  PRESENT,

  /** 已确认缺失（删除成功或本就不在）。 */
  ABSENT,

  /** 无法确认（I/O 失败、路径或身份不可验证）。 */
  UNKNOWN
}
