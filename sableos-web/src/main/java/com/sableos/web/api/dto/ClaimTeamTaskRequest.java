package com.sableos.web.api.dto;

/**
 * 领取共享任务请求（024）。
 *
 * @param expectedVersion 期望版本号（必填）；与 {@code If-Match} 头二选一，两者同时出现必须一致
 * @param startImmediately 是否立即进入执行（要求全部前置已完成），可空
 * @param idempotencyKey 幂等键，可空；也可由请求头 {@code Idempotency-Key} 提供
 */
public record ClaimTeamTaskRequest(
    Long expectedVersion, Boolean startImmediately, String idempotencyKey) {}
