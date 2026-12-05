package com.sableos.core.memory;

import java.time.Instant;

/**
 * 记忆候选实体值对象（027）：含来源 018 鉴权快照、两阶段提交进度与确认审计记录。
 *
 * @param id 候选主键
 * @param profileName 归属 Agent（严禁跨 Agent 可见）
 * @param sourceRunId 触发提取的主运行 ID
 * @param sourceSessionId 来源会话 ID
 * @param sourceOwnerPrincipalId 来源会话归属主体快照
 * @param sourceVisibility 来源可见性快照（protected / unprotected）
 * @param extractionLlmCallId 独立提取调用对应的 llm_calls.id
 * @param extractionTraceId 提取链路 traceId（承接主运行 traceId）
 * @param factSummary 提取模型生成的建议事实原文（脱敏后）
 * @param approvedContent 管理员编辑并最终确认的事实内容
 * @param category 分类
 * @param suggestedScope 模型建议分区（仅展示参考）
 * @param targetScope 管理员确认写入的显式分区
 * @param factFingerprint 规范化事实指纹
 * @param correlationId 确定性写入关联键
 * @param status 状态机
 * @param writeStage 两阶段写入阶段
 * @param writtenEntryId 落地后的后端条目 ID
 * @param sensitiveFlagged 是否命中敏感数据策略需重点复核
 * @param statusReason 拒绝原因 / 敏感告警 / 去重复用 / 对账失败原因
 * @param attemptCount 确认写入尝试次数
 * @param suggestedExpiresAt 模型建议有效期
 * @param expiresAt 候选当前生效的有效期
 * @param reviewedBy 审核操作者
 * @param reviewedAt 审核时间
 * @param createdAt 创建时间
 * @param updatedAt 最近更新时间
 */
public record MemoryCandidate(
    String id,
    String profileName,
    String sourceRunId,
    String sourceSessionId,
    String sourceOwnerPrincipalId,
    String sourceVisibility,
    Long extractionLlmCallId,
    String extractionTraceId,
    String factSummary,
    String approvedContent,
    MemoryCategory category,
    MemoryFactScope suggestedScope,
    MemoryFactScope targetScope,
    String factFingerprint,
    String correlationId,
    CandidateStatus status,
    CandidateWriteStage writeStage,
    String writtenEntryId,
    boolean sensitiveFlagged,
    String statusReason,
    int attemptCount,
    Instant suggestedExpiresAt,
    Instant expiresAt,
    String reviewedBy,
    Instant reviewedAt,
    Instant createdAt,
    Instant updatedAt) {}
