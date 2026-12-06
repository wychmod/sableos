package com.sableos.web.api.dto;

/**
 * 试跑受理结果（202，{@code contracts/preflight-api.md} §1）。
 *
 * @param runId 运行标识
 * @param sessionId 隔离临时会话标识
 * @param mode 运行模式（恒为 {@code PREFLIGHT}）
 * @param status 当前状态（受理时 {@code ACCEPTED}）
 * @param configVersion 不透明配置版本
 * @param deadlineAt 截止时间
 */
public record PreflightAcceptedView(
    String runId,
    String sessionId,
    String mode,
    String status,
    String configVersion,
    String deadlineAt) {}
