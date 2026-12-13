package com.sableos.core.cost;

/**
 * 按 {@code runId} 读取费用估算报告的端口（055）。
 *
 * <p>与 {@link com.sableos.core.run.RunSummaryReader} 同一形状：只按一个 runId 汇总，绝不跨运行累加； 数据全部来自既有 {@link
 * com.sableos.core.run.RunAuditReader}，不新建审计表、不新增数据库列。
 */
public interface RunCostService {

  /**
   * 估算一次运行的费用。
   *
   * @param runId 运行标识；未受理或不存在时调用方不应调用本方法
   * @return 报告（口径见 {@link RunCostReport}）
   */
  RunCostReport readByRunId(String runId);
}
