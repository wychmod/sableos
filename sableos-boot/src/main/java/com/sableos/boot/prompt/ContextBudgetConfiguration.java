package com.sableos.boot.prompt;

import com.sableos.core.prompt.CalibratingTokenEstimator;
import com.sableos.core.prompt.ContextBudgetPolicy;
import com.sableos.core.prompt.ProviderBackedSessionSummarizer;
import com.sableos.core.prompt.SessionSummarizer;
import com.sableos.core.prompt.SessionSummaryStore;
import com.sableos.core.prompt.TokenEstimator;
import com.sableos.core.prompt.ToolResultRefStore;
import com.sableos.core.provider.ProviderService;
import com.sableos.storage.JpaSessionManager;
import com.sableos.storage.prompt.JpaSessionSummaryStore;
import com.sableos.storage.prompt.JpaToolResultRefStore;
import com.sableos.storage.prompt.SessionSummaryRepository;
import com.sableos.storage.prompt.ToolResultRefRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 上下文预算装配（019）：策略、估算器、引用存储、摘要存储与摘要器。
 *
 * <p>表结构与 JPA 归属唯一：实体与 Repository 落在 {@code com.sableos.storage.prompt}，由 {@code SableOsRuntime} 的
 * {@code @EnableJpaRepositories("com.sableos.storage")} 自动扫描；本类只做显式 {@code @Bean} 接线（与 storage
 * 其他适配器同口径）。
 *
 * <p>{@link ProviderBackedSessionSummarizer} 依赖 {@link ProviderService}：无 provider
 * 的轻量上下文里它可缺席，此时摘要不生成， 只走预算与引用（Phase 1 行为）。若部署者显式配置了 {@code
 * sableos.context.summary.provider/model}，摘要调用使用临时 Profile 覆盖 provider / model，否则复用当前 Agent 的配置。
 */
@Configuration
@EnableConfigurationProperties(ContextBudgetProperties.class)
public class ContextBudgetConfiguration {

  /** 047：上下文取舍诊断的进程内暂存。即使 {@code enabled=false} 也注册——读端点用它区分「没有诊断」与「运行不存在」， 只是关闭时不会有任何记录写入。 */
  @Bean
  public com.sableos.core.prompt.ContextDiagnosticsStore contextDiagnosticsStore(
      ContextBudgetProperties properties) {
    return new com.sableos.core.prompt.ContextDiagnosticsStore(
        properties.diagnosticsMaxRuns(),
        properties.diagnosticsMaxTurnsPerRun(),
        properties.diagnosticsEnabled());
  }

  @Bean
  public ContextBudgetPolicy contextBudgetPolicy(ContextBudgetProperties properties) {
    return properties.toPolicy();
  }

  @Bean
  public TokenEstimator tokenEstimator(ContextBudgetPolicy policy) {
    return new CalibratingTokenEstimator(policy);
  }

  /**
   * 引用存储：原文回退读取口由 {@code JpaSessionManager} 提供（它同时是 {@code SessionManager}），
   * 因此回查逻辑只有一份实现，不新增第二套历史解析。
   */
  @Bean
  public ToolResultRefStore toolResultRefStore(
      ToolResultRefRepository repository,
      JpaSessionManager sessionManager,
      ObjectProvider<com.sableos.core.artifact.ArtifactContentReader> artifactReaderProvider,
      ObjectProvider<com.sableos.core.prompt.ToolResultCachePublisher> cachePublisherProvider) {
    // 034 外置派生缓存读 / 写口缺席时（轻量装配）退回纯内联语义，019 行为不变。
    return new JpaToolResultRefStore(
        repository,
        sessionManager,
        artifactReaderProvider.getIfAvailable(),
        cachePublisherProvider.getIfAvailable());
  }

  @Bean
  public SessionSummaryStore sessionSummaryStore(SessionSummaryRepository repository) {
    return new JpaSessionSummaryStore(repository);
  }

  /**
   * 摘要器：有 {@link ProviderService} 时走 {@code ProviderService.chat}（落 {@code llm_calls} 并按 018 关联
   * {@code run_id}）；无 provider 时返回 null，摘要能力关闭。
   */
  @Bean
  public SessionSummarizer sessionSummarizer(
      ObjectProvider<ProviderService> providerService,
      ContextBudgetProperties properties,
      ContextBudgetPolicy policy,
      TokenEstimator estimator) {
    ProviderService service = providerService.getIfAvailable();
    if (service == null) {
      return null;
    }
    // 047：摘要器按「摘要所用 provider / model」的窗口计算输入预算，因此必须拿到策略与估算器。
    return new ProviderBackedSessionSummarizer(
        service, properties.summaryProvider(), properties.summaryModel(), policy, estimator);
  }
}
