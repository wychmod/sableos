package com.sableos.core.run;

/**
 * 按 {@code runId} 读取运行摘要的端口（035 FR-005）。
 *
 * <p>与 {@link SessionAuditReader} 的会话口径分开：本端口只按一个 {@code runId} 汇总，绝不跨运行累加（FR-007）。 实现在 {@link
 * AuditRunSummaryReader}，数据全部来自既有 {@link RunAuditReader}，不新建审计表、不新增数据库列。
 */
public interface RunSummaryReader {

  /**
   * 汇总一次运行的摘要。
   *
   * @param runId 运行标识；未受理或不存在时调用方不应调用本方法
   * @return 五项计数（口径见 {@link RunSummary}）
   */
  RunSummary readByRunId(String runId);
}
