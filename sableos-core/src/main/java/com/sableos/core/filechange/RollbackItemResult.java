package com.sableos.core.filechange;

/**
 * 单条变更的回退结果明细（025）。
 *
 * @param changeId 变更标识
 * @param resolvedRealPath 规范真实路径
 * @param outcome 结果分类
 * @param expectedPostVersionHash 回退前置条件：写后版本哈希
 * @param actualCurrentVersionHash 回退时实盘哈希
 * @param restoredVersionHash 成功恢复后的版本哈希（未恢复为 {@code null}）
 * @param detail 可追溯说明（不含文件内容）
 */
public record RollbackItemResult(
    String changeId,
    String resolvedRealPath,
    RollbackItemOutcome outcome,
    String expectedPostVersionHash,
    String actualCurrentVersionHash,
    String restoredVersionHash,
    String detail) {}
