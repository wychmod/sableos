package com.sableos.core.tool;

/** 按运行与工具调用号回查刚落库的 {@code tool_invocations.id}。 */
public interface ToolInvocationIdLookup {

  /**
   * 查找最近一条匹配审计行的主键。
   *
   * @param runId 运行标识
   * @param toolCallId 工具调用标识
   * @return 主键；没有记录时返回 null
   */
  Long findLatestId(String runId, String toolCallId);
}
