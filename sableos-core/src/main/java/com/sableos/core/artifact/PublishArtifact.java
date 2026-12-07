package com.sableos.core.artifact;

import java.time.Instant;

/**
 * 登记请求（契约 §1）。生产端已把不可变派生文件发布到受管路径，本记录只描述来源与保留诉求。
 *
 * @param category 产物类别
 * @param storageKey 由生产端在类别受管根内分配的相对存储键
 * @param sourceRunId 018 运行 ID（必填；未知运行按受保护处理）
 * @param sourceObjectId 类别对应的来源对象 ID（引用 / 变更 / 附件）
 * @param sourceSessionId 来源会话（可得时填）
 * @param retainUntil 单件延长到的时刻（可为 null；不影响类别 TTL 起算）
 */
public record PublishArtifact(
    ArtifactCategory category,
    String storageKey,
    String sourceRunId,
    String sourceObjectId,
    String sourceSessionId,
    Instant retainUntil) {}
