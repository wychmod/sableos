package com.sableos.core.diagnostics;

import com.sableos.core.mcp.CredentialStatus;

/**
 * Provider 的安全元信息投影（031）：只说明协议类型、是否已登记实例与凭据配置态， 绝不携带密钥、端点或原始配置。
 *
 * @param type 有效协议类型（如 {@code openai} / {@code dashscope} / {@code mock}）
 * @param registered 显式实例映射中是否已登记
 * @param credentialStatus 凭据配置态；{@code null} 表示没有可验证的观测
 */
public record ProviderMetadata(
    String type, boolean registered, CredentialStatus credentialStatus) {}
