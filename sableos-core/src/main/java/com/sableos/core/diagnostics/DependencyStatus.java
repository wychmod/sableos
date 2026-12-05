package com.sableos.core.diagnostics;

/** 依赖状态（031）：MCP 直接映射 028 权威快照，Provider 默认表示未做连通探测。 */
public enum DependencyStatus {
  /** 权威快照当前报告可用。 */
  AVAILABLE,
  /** 已尝试连接并由快照报告失联。 */
  UNREACHABLE,
  /** 缺失或停用的配置，或 Provider 缺少有效实例。 */
  UNCONFIGURED,
  /** 已登记但本路径没有连通性观测。 */
  UNCHECKED,
  /** 定义存在而可用快照缺失，或来源当前无法给出可信结果。 */
  UNKNOWN
}
