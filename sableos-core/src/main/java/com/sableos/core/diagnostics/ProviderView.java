package com.sableos.core.diagnostics;

import com.sableos.core.mcp.CredentialStatus;
import com.sableos.core.provider.ModelCapability;

/**
 * 实际 Provider 与模型的只读投影（031）。
 *
 * @param name Provider 名
 * @param model 模型名
 * @param type 协议类型
 * @param configState 配置生效状态
 * @param credentialStatus 凭据配置态；{@code null} 表示没有可验证的观测
 * @param dependencyStatus 连通性观测；本路径默认 {@link DependencyStatus#UNCHECKED}
 * @param capabilitySource 020 能力来源；仅有效实例给出
 */
public record ProviderView(
    String name,
    String model,
    String type,
    ProviderConfigState configState,
    CredentialStatus credentialStatus,
    DependencyStatus dependencyStatus,
    ModelCapability.CapabilitySource capabilitySource) {}
