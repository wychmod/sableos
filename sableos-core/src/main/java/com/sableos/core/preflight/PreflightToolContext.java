package com.sableos.core.preflight;

import com.sableos.core.tool.SideEffectClass;

/**
 * 试跑裁决输入：工具名、副作用类别与原始入参。
 *
 * @param toolName 模型请求的工具名
 * @param sideEffectClass 工具声明的副作用类别
 * @param readOnly 工具是否声明只读
 * @param argumentsJson 原始入参 JSON（仅用于受控 HTTP 目标核对）
 */
public record PreflightToolContext(
    String toolName, SideEffectClass sideEffectClass, boolean readOnly, String argumentsJson) {

  public PreflightToolContext {
    sideEffectClass = (sideEffectClass == null) ? SideEffectClass.UNKNOWN : sideEffectClass;
  }
}
