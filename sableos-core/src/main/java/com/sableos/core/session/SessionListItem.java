package com.sableos.core.session;

import com.sableos.core.security.SessionVisibility;
import java.time.Instant;

/**
 * 会话搜索结果的轻量摘要项（026）：只带可见元数据与消息条数，不携带对话正文。
 *
 * @param id 会话标识
 * @param profileName Agent 名
 * @param channel 触发渠道
 * @param userId 渠道用户标识
 * @param status 会话状态
 * @param createdAt 创建时间
 * @param lastActiveAt 最后活跃时间（主排序键）
 * @param messageCount 历史消息条数
 * @param ownerPrincipalId 归属主体（旧行为空）
 * @param visibility 可见性
 */
public record SessionListItem(
    String id,
    String profileName,
    String channel,
    String userId,
    String status,
    Instant createdAt,
    Instant lastActiveAt,
    int messageCount,
    String ownerPrincipalId,
    SessionVisibility visibility) {}
