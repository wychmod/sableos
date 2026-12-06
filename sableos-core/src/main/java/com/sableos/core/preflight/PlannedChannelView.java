package com.sableos.core.preflight;

/**
 * 报告中的计划通知渠道视图（只出现允许披露的逻辑名与类型）。
 *
 * @param toolCallId 对应 notify 调用标识
 * @param channel 逻辑渠道名
 * @param type 渠道类型；未知时为 null
 */
public record PlannedChannelView(String toolCallId, String channel, String type) {}
