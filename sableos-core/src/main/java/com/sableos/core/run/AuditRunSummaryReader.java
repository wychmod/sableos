package com.sableos.core.run;

import java.util.Objects;

/**
 * 基于既有运行审计的摘要实现（035）。
 *
 * <p>只做「按 {@code runId} 读审计 → 汇总」两步，聚合口径单点在 {@link RunSummary#aggregate}；本类不缓存、不加锁， 每次调用都读当前审计
 * ——运行尚未结束时读到的就是截至目前的部分计数。
 */
public final class AuditRunSummaryReader implements RunSummaryReader {

  private final RunAuditReader auditReader;

  public AuditRunSummaryReader(RunAuditReader auditReader) {
    this.auditReader = Objects.requireNonNull(auditReader, "auditReader 不能为空");
  }

  @Override
  public RunSummary readByRunId(String runId) {
    Objects.requireNonNull(runId, "runId 不能为空");
    return RunSummary.aggregate(auditReader.readByRunId(runId));
  }
}
