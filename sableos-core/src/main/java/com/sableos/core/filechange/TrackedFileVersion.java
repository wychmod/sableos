package com.sableos.core.filechange;

import java.time.Instant;

/**
 * 会话级已读 / 已提交文件版本记录（025）。
 *
 * @param sessionId 会话标识（追踪严格按会话隔离，绝不跨会话共享）
 * @param runId 记录时的运行标识，可为空（CLI 直连等无运行场景）
 * @param version 记录的文件版本快照
 * @param recordedAt 记录时间
 */
public record TrackedFileVersion(
    String sessionId, String runId, FileVersion version, Instant recordedAt) {}
