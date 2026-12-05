package com.sableos.core.memory;

import java.time.Instant;

/**
 * 结构化长期记忆条目视图（027）：用于按需召回打分、过期核心标注、来源核对与授权作废。
 *
 * @param entryId 后端条目 ID
 * @param profileName 所属 Agent（隔离键）
 * @param scope 分区
 * @param content 事实正文
 * @param createdAt 创建时间
 * @param metadata 来源 / 时效 / 作废 / 关联键元信息（可为 null，等价于无元信息）
 * @param backendRelevanceScore 后端给出的语义相关度（Mem0 搜索时可用，其余为 null）
 */
public record MemoryEntryRecord(
    String entryId,
    String profileName,
    MemoryFactScope scope,
    String content,
    Instant createdAt,
    MemoryFactMetadata metadata,
    Double backendRelevanceScore) {

  /** 是否已授权作废。 */
  public boolean isInvalidated() {
    return metadata != null && metadata.isInvalidated();
  }

  /** 在给定时刻是否已过期。 */
  public boolean isExpiredAt(Instant now) {
    return metadata != null && metadata.isExpiredAt(now);
  }
}
