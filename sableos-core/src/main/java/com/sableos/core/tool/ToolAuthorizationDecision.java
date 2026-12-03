package com.sableos.core.tool;

/**
 * 一次执行前授权裁决的结果。
 *
 * @param allowed 是否允许执行
 * @param reason 拒绝原因（允许时为 null）
 * @param message 可读说明（拒绝时带 {@code [DENIED:<reason>]} 前缀，直接进审计与工具结果）
 */
public record ToolAuthorizationDecision(boolean allowed, ToolDenialReason reason, String message) {

  /** 允许执行。 */
  public static ToolAuthorizationDecision allow() {
    return new ToolAuthorizationDecision(true, null, null);
  }

  /** 拒绝执行。 */
  public static ToolAuthorizationDecision deny(ToolDenialReason reason, String message) {
    return new ToolAuthorizationDecision(false, reason, message);
  }
}
