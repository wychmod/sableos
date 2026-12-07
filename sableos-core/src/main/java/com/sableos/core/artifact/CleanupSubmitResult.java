package com.sableos.core.artifact;

/**
 * 受理结果（契约 §3）：{@code replay=true} 表示同键同范围重放，HTTP 返回 200；新批次返回 202。
 *
 * @param run 批次当前视图
 * @param replay 是否为幂等重放
 */
public record CleanupSubmitResult(CleanupRun run, boolean replay) {}
