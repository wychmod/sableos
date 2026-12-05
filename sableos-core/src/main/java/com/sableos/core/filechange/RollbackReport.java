package com.sableos.core.filechange;

import java.time.Instant;
import java.util.List;

/**
 * 一次回退请求的可追溯报告（025）。部分冲突不阻断其他可恢复文件的回退。
 *
 * @param runId 运行标识
 * @param rollbackTraceId 本次回退的链路标识
 * @param operatorPrincipalId 执行回退的已验证主体 ID
 * @param executedAt 执行时间
 * @param results 逐条结果（按 {@code changeSeq DESC} 处理顺序）
 * @param uncoveredNotices 未覆盖提示
 * @param restoredCount 成功恢复条数
 * @param conflictCount 冲突保留条数
 * @param blockedCount 被沙箱 / 文件系统阻断条数
 * @param skippedCount 跳过条数
 */
public record RollbackReport(
    String runId,
    String rollbackTraceId,
    String operatorPrincipalId,
    Instant executedAt,
    List<RollbackItemResult> results,
    List<UncoveredChangeNotice> uncoveredNotices,
    int restoredCount,
    int conflictCount,
    int blockedCount,
    int skippedCount) {

  public RollbackReport {
    results = List.copyOf(results);
    uncoveredNotices = List.copyOf(uncoveredNotices);
  }
}
