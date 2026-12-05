package com.sableos.web.api.dto;

/**
 * 拒绝候选请求（027，可为空对象）。
 *
 * @param reason 可选拒绝原因（仅入日志与状态说明，已净化）
 */
public record RejectCandidateRequest(String reason) {}
