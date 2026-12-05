package com.sableos.core.filechange;

/**
 * 预览中的单条变更（025）。
 *
 * @param record 变更记录
 * @param currentVersionMatchesPost 当前实盘版本是否仍等于写后版本
 * @param currentDiskHash 当前实盘哈希（不存在时为 {@link FileVersion#ABSENT_HASH}）
 * @param rollbackEligible 是否可安全回退
 * @param ineligibleReason 不可回退原因码（如 {@code FILE_MODIFIED_EXTERNALLY} / {@code SNAPSHOT_MISSING}）
 */
public record FileChangePreviewItem(
    FileChangeRecord record,
    boolean currentVersionMatchesPost,
    String currentDiskHash,
    boolean rollbackEligible,
    String ineligibleReason) {}
