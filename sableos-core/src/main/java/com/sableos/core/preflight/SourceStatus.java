package com.sableos.core.preflight;

/** 试跑数据来源的实际状态。 */
public enum SourceStatus {
  /** 实际取得数据。 */
  READ,
  /** 尝试读取但失败。 */
  FAILED
}
