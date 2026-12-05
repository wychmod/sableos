package com.sableos.web.api.dto;

import java.time.Instant;

/**
 * 授权手工写入长期记忆请求（027）。
 *
 * @param scope 必填显式分区（CORE / ARCHIVAL）
 * @param content 事实正文（1..2000 字符）
 * @param category 可选分类
 * @param expiresAt 可选有效期（必须晚于当前时间；null 表示永不过期）
 */
public record CreateMemoryEntryRequest(
    String scope, String content, String category, Instant expiresAt) {}
