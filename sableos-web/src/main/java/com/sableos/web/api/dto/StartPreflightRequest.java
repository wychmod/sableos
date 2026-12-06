package com.sableos.web.api.dto;

/**
 * 试跑受理请求（030，{@code contracts/preflight-api.md} §1）。
 *
 * <p>只接受试跑指令；会话、模式与运行标识均由服务端决定，请求体里出现草稿、自定义接收器或任意会话字段时由 {@code PreflightApiController} 直接 400。
 *
 * @param message 试跑指令（非空，至多 32768 字符）
 */
public record StartPreflightRequest(String message) {}
