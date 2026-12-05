package com.sableos.memory.extraction;

import com.sableos.core.memory.MemoryCategory;
import com.sableos.core.memory.MemoryFactScope;

/**
 * 一条提取出的候选草案（027）。
 *
 * @param summary 事实摘要（已脱敏）
 * @param category 分类
 * @param suggestedScope 模型建议分区（仅展示参考，确认时必须由管理员显式选择）
 * @param ttlDays 模型建议有效天数（可空）
 */
record ExtractedFact(
    String summary, MemoryCategory category, MemoryFactScope suggestedScope, Integer ttlDays) {}
