package com.sableos.core.eval;

import com.sableos.core.tool.ToolPreExecutionGuard;

/**
 * 评测工具守卫（059 FR-007 / D-02 第二级）：评测运行里，写 / 外发 / Shell 类工具<b>无条件</b>拒绝。
 *
 * <p><b>为什么还需要它</b>：第一级是 021 授权——评测运行的 {@code ToolGrant} 只含题目白名单，写工具不在集合里就会被 {@code
 * DENY}。但题库是人写的，某题误把 {@code write_file} 写进 {@code allowedTools} 时，授权层会照单放行。
 * 评测的隔离必须做到「配置错也不写」，所以第二道守卫不读配置、不看题目，只认工具名。
 *
 * <p><b>只对评测运行生效</b>：其它运行（普通 / 试跑）的 {@code check} 一律放行，守卫对既有语义零影响。
 *
 * <p><b>拒绝原因固定前缀</b>：{@code [DENIED:EVAL]}，与 {@code [DENIED:HOOK_PRE_TOOL]} / {@code
 * [DENIED:ARGUMENT_POLICY]} 同族，便于按原因码检索审计。
 */
public final class EvalToolGuard implements ToolPreExecutionGuard {

  /** 拒绝原因码前缀。 */
  public static final String REASON_CODE = "[DENIED:EVAL]";

  @Override
  public Decision check(String toolName, String argumentsJson) {
    if (!EvalRuns.current()) {
      return Decision.allow();
    }
    if (!EvalToolClasses.hasSideEffects(toolName)) {
      return Decision.allow();
    }
    return Decision.deny(REASON_CODE + " 评测运行不开放有副作用的工具：" + safe(toolName));
  }

  /** 供测试与诊断：给出拒绝原因（不判断运行上下文）。 */
  public static String denialReason(String toolName) {
    return REASON_CODE + " 评测运行不开放有副作用的工具：" + safe(toolName);
  }

  private static String safe(String value) {
    return value == null ? "" : value.replaceAll("[\r\n]", "_");
  }
}
