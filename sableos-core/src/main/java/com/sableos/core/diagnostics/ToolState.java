package com.sableos.core.diagnostics;

/** 声明工具的实际可用状态（031），复用 021 的有效范围与裁决语义。 */
public enum ToolState {
  /** 进入常用直发范围且可执行。 */
  EAGER,
  /** 进入按需发现范围且可执行。 */
  DEFERRED,
  /** 未在工具目录中注册。 */
  MISSING,
  /** 已注册但当前被禁用或依赖服务不可用。 */
  UNAVAILABLE,
  /** 存在且可用，但不在本次默认授权范围内。 */
  DENIED
}
