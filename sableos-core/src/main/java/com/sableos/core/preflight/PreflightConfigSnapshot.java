package com.sableos.core.preflight;

import com.sableos.core.profile.Profile;
import java.time.Instant;

/**
 * 一次试跑捕获的配置快照。
 *
 * <p>{@code profile} 与 {@code staticContext} 只保留在运行内存，供实际执行与报告标注版本；{@code configVersion} 是不透明修订号，
 * 不含密钥、URL 凭据或底层令牌。
 *
 * @param profile 捕获的已登记 Agent 配置
 * @param staticContext 正式 {@code ContextLoader} 组装的静态上下文
 * @param configVersion 不透明配置版本标识
 * @param observedAt 观察并捕获输入的时刻
 */
public record PreflightConfigSnapshot(
    Profile profile, String staticContext, String configVersion, Instant observedAt) {}
