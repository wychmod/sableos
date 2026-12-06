package com.sableos.core.preflight;

import java.time.Instant;

/**
 * 报告中的配置版本视图（安全字段）。
 *
 * @param source 配置来源
 * @param version 不透明版本标识
 * @param observedAt 捕获时刻
 */
public record PreflightConfigView(
    PreflightConfigSource source, String version, Instant observedAt) {}
