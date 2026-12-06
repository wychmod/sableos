package com.sableos.core.preflight;

import com.sableos.core.hook.HookExecutionMode;
import com.sableos.core.hook.HookExecutionStatus;
import com.sableos.core.hook.HookPoint;

/**
 * 报告中的 Hook 步骤（按 029 审计事实渲染）。
 *
 * @param hookId 规则标识
 * @param hookName 规则名
 * @param hookPoint 触发节点
 * @param toolCallId 关联工具调用（结束节点为 null）
 * @param status 执行状态
 * @param executionMode 实际执行方式
 * @param reason 安全摘要
 */
public record HookStepView(
    String hookId,
    String hookName,
    HookPoint hookPoint,
    String toolCallId,
    HookExecutionStatus status,
    HookExecutionMode executionMode,
    String reason) {

  public HookStepView {
    executionMode = executionMode == null ? HookExecutionMode.REAL : executionMode;
  }
}
