package com.sableos.core.filechange;

import java.util.List;

/** 引用核查接口（025）：检查是否存在其他未终结运行 / 工单仍绑定该工作区。 */
@FunctionalInterface
public interface WorkspaceReferenceChecker {

  /**
   * 找出仍绑定该工作区的活动引用。
   *
   * @param excludeRunId 发起清理的运行自身（不计入）
   */
  List<String> findActiveReferences(String workspaceId, String excludeRunId);
}
