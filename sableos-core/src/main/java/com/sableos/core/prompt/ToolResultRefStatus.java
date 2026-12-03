package com.sableos.core.prompt;

/** 超预算工具结果引用的对外状态（契约 §3.1）。 */
public enum ToolResultRefStatus {

  /** 派生缓存有效，直接可读。 */
  AVAILABLE,

  /** 派生缓存已失效或被 034 清理，已自动回退读取原始工具返回记录或原始会话历史。 */
  FALLBACK_RAW_RECORD,

  /** 派生缓存已过期且原始记录按保留策略不可再查。 */
  EXPIRED,

  /** 引用源不可访问或原文缺失。 */
  UNAVAILABLE
}
