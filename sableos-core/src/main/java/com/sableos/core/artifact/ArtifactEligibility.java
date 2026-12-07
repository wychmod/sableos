package com.sableos.core.artifact;

/** 预览中的清理资格（契约 §2）。 */
public enum ArtifactEligibility {

  /** 当前满足清理条件。 */
  ELIGIBLE,

  /** 存在阻止理由。 */
  RETAINED
}
