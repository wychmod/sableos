package com.sableos.core.task;

import java.time.Instant;
import java.util.Map;

/**
 * 共享任务的重要变更审计记录（024），与 {@code team_task_audit} 表一一对应。
 *
 * @param id 自增审计流水号
 * @param taskId 目标任务 ID
 * @param scopeId 所属范围 ID
 * @param action 动作（{@code CREATED} / {@code ASSIGNED} / {@code CLAIMED} / {@code UPDATED} / {@code
 *     STATUS_CHANGED} / {@code DEPENDENCIES_UPDATED} / {@code CANCELLED}）
 * @param actorPrincipalId 实际操作者主体 ID（服务端已验证）
 * @param fromStatus 变更前状态，创建时为 null
 * @param toStatus 变更后状态
 * @param fromVersion 变更前版本号，创建时为 null
 * @param toVersion 变更后版本号
 * @param detail 结构化变更明细
 * @param idempotencyKey 调用方幂等键，可空
 * @param requestFingerprint 规范化请求体的 SHA-256 hex，可空
 * @param traceId 当前链路标识，可空
 * @param createdAt 落库时间
 */
public record TeamTaskAuditEntry(
    long id,
    String taskId,
    String scopeId,
    String action,
    String actorPrincipalId,
    TeamTaskStatus fromStatus,
    TeamTaskStatus toStatus,
    Long fromVersion,
    long toVersion,
    Map<String, Object> detail,
    String idempotencyKey,
    String requestFingerprint,
    String traceId,
    Instant createdAt) {

  public TeamTaskAuditEntry {
    detail = (detail == null) ? Map.of() : Map.copyOf(detail);
  }
}
