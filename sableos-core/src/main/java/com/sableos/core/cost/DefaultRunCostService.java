package com.sableos.core.cost;

import com.sableos.core.run.RunAuditReader;
import java.util.Objects;

/**
 * 基于既有运行审计的费用估算实现（055）。
 *
 * <p>只做「按 runId 读审计 → 估算」两步，计价口径单点在 {@link RunCostEstimator}；本类不缓存、不加锁， 每次调用都读当前审计 ——
 * 运行尚未结束时读到的就是截至目前的部分费用。
 */
// 规格与 plan 固定类名为 DefaultRunCostService；PMD 的 Impl 后缀规则对「Default 前缀 + 接口名」属机械误报
// （与 033 的 DefaultSingleRunService 同一先例）。
@SuppressWarnings("PMD.ServiceOrDaoClassShouldEndWithImplRule")
public final class DefaultRunCostService implements RunCostService {

  private final RunAuditReader auditReader;
  private final RunCostEstimator estimator;

  public DefaultRunCostService(RunAuditReader auditReader, PricingCatalog catalog) {
    this.auditReader = Objects.requireNonNull(auditReader, "auditReader 不能为空");
    this.estimator = new RunCostEstimator(catalog);
  }

  /** 直接注入已装配的估算器（便于按需替换口径，例如测试里的显式虚拟价）。 */
  public DefaultRunCostService(RunAuditReader auditReader, RunCostEstimator estimator) {
    this.auditReader = Objects.requireNonNull(auditReader, "auditReader 不能为空");
    this.estimator = Objects.requireNonNull(estimator, "estimator 不能为空");
  }

  @Override
  public RunCostReport readByRunId(String runId) {
    Objects.requireNonNull(runId, "runId 不能为空");
    return estimator.estimate(runId, auditReader.readByRunId(runId).llmCalls());
  }
}
