package com.sableos.core.artifact;

/**
 * 获取读取权的结果（契约 §1）。
 *
 * @param availability 当前可用性；{@code AVAILABLE} 时 {@code lease} 非空
 * @param lease 受管文件租约；不可用时为 {@code null}
 */
public record ArtifactAcquisition(ArtifactAvailability availability, ArtifactLease lease) {}
