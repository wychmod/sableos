package com.sableos.core.memory;

/** 提取命中敏感数据时的处理策略（027）。 */
public enum SensitiveExtractionPolicy {
  /** 直接跳过该条事实并记录可读原因。 */
  SKIP,
  /** 脱敏后入库并标记需管理员重点复核。 */
  FLAG_FOR_REVIEW
}
