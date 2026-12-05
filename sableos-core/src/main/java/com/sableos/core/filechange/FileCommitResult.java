package com.sableos.core.filechange;

/**
 * 受保护提交完成结果（025）。
 *
 * @param record 已落库的变更记录
 * @param preVersion 写前版本
 * @param postVersion 写后版本
 * @param protectionLevel 本次提交实际达成的保护级别
 * @param summaryMessage 面向用户的简短结果说明
 */
public record FileCommitResult(
    FileChangeRecord record,
    FileVersion preVersion,
    FileVersion postVersion,
    CommitProtectionLevel protectionLevel,
    String summaryMessage) {}
