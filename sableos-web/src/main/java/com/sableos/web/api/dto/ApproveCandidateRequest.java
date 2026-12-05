package com.sableos.web.api.dto;

import java.time.Instant;

/**
 * 批准候选请求（027）。
 *
 * @param scope 必填显式分区（CORE / ARCHIVAL），系统不猜测
 * @param content 可选编辑后事实内容（1..2000 字符），省略沿用候选原文
 * @param category 可选覆盖分类
 * @param expiresAt 可选有效期（必须晚于当前时间；null 表示永不过期）
 */
public record ApproveCandidateRequest(
    String scope, String content, String category, Instant expiresAt) {}
