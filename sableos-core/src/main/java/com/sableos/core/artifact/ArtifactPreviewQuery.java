package com.sableos.core.artifact;

/**
 * 预览查询（契约 §2）。
 *
 * @param category 类别过滤（null 表示不过滤）
 * @param limit 每页条数（1–100）
 * @param cursor 上页返回的分页游标（null 表示首页）
 */
public record ArtifactPreviewQuery(ArtifactCategory category, int limit, String cursor) {}
