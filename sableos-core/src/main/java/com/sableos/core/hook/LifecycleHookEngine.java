package com.sableos.core.hook;

import com.sableos.core.profile.Profile;
import com.sableos.core.run.RunEvent;
import com.sableos.core.run.RunRecord;
import com.sableos.core.tool.SideEffectClass;
import com.sableos.core.tool.ToolExecutionMode;
import com.sableos.core.tool.ToolResult;
import java.util.List;

/** 生命周期 Hook 引擎（core 内核，零反向依赖）。 */
public interface LifecycleHookEngine {

  /** 刷新内存只读规则快照（规则 CRUD 提交后调用）。 */
  void reloadRules();

  /**
   * 步骤 (3) {@code PRE_TOOL} 评估：按确定性优先级串行执行，任一规则 DENY / 超时 / 异常 / 返回不可识别决定立即 fail-closed 短路。绝不向上抛异常。
   */
  PreToolHookOutcome evaluatePreTool(PreToolHookRequest request);

  /**
   * 步骤 (6) {@code POST_TOOL} 分发：消费与 {@code TOOL_FINISHED} 相同的 eventId 与实际结果摘要。 单 Hook
   * 有界超时且兄弟独立隔离；失败只落 {@code hook_executions}，绝不抛异常、绝不篡改原 ToolResult。
   */
  List<HookExecutionResult> dispatchPostTool(PostToolHookRequest request);

  /** {@code RUN_END} 分发：仅在 RunCoordinator 赢得单终态 CAS 且发布唯一 {@code RUN_TERMINAL} 后调用一次。 */
  List<HookExecutionResult> dispatchRunEnd(RunEndHookRequest request);

  /** {@code PRE_TOOL} 评估输入。 */
  record PreToolHookRequest(
      String eventId,
      String runId,
      String sessionId,
      String traceId,
      Profile profile,
      String toolCallId,
      String toolName,
      SideEffectClass sideEffectClass,
      String rawArgumentsJson) {}

  /** {@code POST_TOOL} 分发输入。 */
  record PostToolHookRequest(
      String eventId,
      String runId,
      String sessionId,
      String traceId,
      Profile profile,
      String toolCallId,
      String toolName,
      SideEffectClass sideEffectClass,
      ToolExecutionMode executionMode,
      ToolResult actualResult,
      long toolDurationMs) {}

  /** {@code RUN_END} 分发输入。 */
  record RunEndHookRequest(String eventId, RunRecord terminalRun, RunEvent terminalEvent) {}
}
