package com.sableos.boot.cost;

import com.sableos.core.cost.DefaultRunCostService;
import com.sableos.core.cost.PricingCatalog;
import com.sableos.core.cost.RunCostEstimator;
import com.sableos.core.cost.RunCostService;
import com.sableos.core.run.RunAuditReader;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 费用估算的装配（055）。
 *
 * <p>{@link PricingCatalog} 在装配期构造即校验：负价、非法币种、重复键、多版本未指定一律启动失败。全量数据来自 既有 {@link
 * RunAuditReader}，零新增表、零新增迁移。
 */
@Configuration
@EnableConfigurationProperties(PricingProperties.class)
public class CostConfiguration {

  /**
   * 计价索引（启动期校验点）。
   *
   * <p>作为 Bean 暴露而不是每次现建：校验必须发生在启动期，而不是等到第一次有人查费用时才炸；同时 CLI 与管理端共用同一份不可变索引。
   */
  @Bean
  public PricingCatalog pricingCatalog(PricingProperties properties) {
    return properties.toCatalog();
  }

  @Bean
  public RunCostEstimator runCostEstimator(PricingCatalog pricingCatalog) {
    return new RunCostEstimator(pricingCatalog);
  }

  /** 按 runId 的费用报告（Web 端点与 CLI 共用同一实现）。 */
  @Bean
  public RunCostService runCostService(
      RunAuditReader runAuditReader, RunCostEstimator runCostEstimator) {
    return new DefaultRunCostService(runAuditReader, runCostEstimator);
  }
}
