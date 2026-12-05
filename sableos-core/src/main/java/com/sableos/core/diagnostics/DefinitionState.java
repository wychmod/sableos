package com.sableos.core.diagnostics;

/**
 * Agent 主定义的磁盘对照状态（031）。
 *
 * <p>报告始终使用已登记的 {@code Profile}；本枚举只说明磁盘上的 {@code AGENT.md} 能否派生为同一份登记对象。
 */
public enum DefinitionState {
  /** 当前磁盘声明派生的 Profile 与登记对象一致。 */
  MATCHES_REGISTERED,
  /** 当前磁盘声明可解析但与登记对象不同，尚未重新登记。 */
  PENDING_RELOAD,
  /** 已登记 Profile 对应的主定义文件暂未找到。 */
  MISSING,
  /** 解析失败或文件来源违反边界。 */
  INVALID,
  /** 因文件许可或 I/O 错误无法确认磁盘状态。 */
  UNKNOWN
}
