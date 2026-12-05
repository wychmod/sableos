package com.sableos.boot;

import com.sableos.core.memory.MemoryCandidateStore;
import com.sableos.core.memory.MemoryConfirmationService;
import com.sableos.core.memory.MemoryExtractor;
import com.sableos.core.memory.MemoryProvider;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.provider.ProviderService;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.session.SessionManager;
import com.sableos.memory.LongTermMemoryStore;
import com.sableos.memory.Mem0Mode;
import com.sableos.memory.MemoryService;
import com.sableos.memory.MemoryServiceImpl;
import com.sableos.memory.confirmation.MemoryConfirmationServiceImpl;
import com.sableos.memory.confirmation.StartupMemoryReconciler;
import com.sableos.memory.extraction.LlmMemoryExtractor;
import com.sableos.memory.extraction.MemoryExtractionExecutor;
import com.sableos.memory.extraction.MemoryExtractionProperties;
import com.sableos.memory.extraction.MemoryRecallProperties;
import com.sableos.memory.extraction.MemoryReconciliationProperties;
import com.sableos.memory.store.MarkdownMemoryStore;
import com.sableos.memory.store.Mem0MemoryStore;
import com.sableos.memory.store.SqliteMemoryStore;
import com.sableos.memory.tool.MemoryTools;
import com.sableos.storage.LlmCallRepository;
import com.sableos.storage.memory.JpaMemoryCandidateStore;
import com.sableos.storage.memory.MemoryCandidateRepository;
import com.sableos.storage.memory.MemoryEntryRepository;
import java.nio.file.Path;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/**
 * 长期记忆的装配配置：按 {@code memory.backend} 选择后端，把 {@link MemoryService} 注册为 {@link MemoryProvider}，并提供
 * {@link MemoryTools} bean 供 {@code ToolConfiguration} 注册。
 *
 * <p>{@code MemoryService} 是容器内唯一的 {@link MemoryProvider}——装配确定性靠「无第二处定义」，刻意不用
 * {@code @ConditionalOnMissingBean}（在常规 {@code @Configuration} 上条件求值依赖解析顺序，不可靠）。
 *
 * <p>027 起追加：候选存储、后台提取执行器与提取器、两阶段确认服务、启动对账。后台提取执行器<b>不注册第二个 {@code TaskDecorator}</b>，改用 018 {@code
 * RuntimeContextSnapshot} 显式传播上下文。
 */
@Configuration
@EnableConfigurationProperties({
  MemoryExtractionProperties.class,
  MemoryReconciliationProperties.class,
  MemoryRecallProperties.class
})
public class MemoryConfiguration {

  @Bean
  public MemoryService memoryService(
      LongTermMemoryStore store, Clock clock, MemoryRecallProperties recallProperties) {
    return new MemoryServiceImpl(
        store,
        clock,
        recallProperties.minScore(),
        recallProperties.maxArchivalEntries(),
        recallProperties.maxArchivalChars());
  }

  @Bean
  public MemoryTools memoryTools(MemoryService memoryService) {
    return new MemoryTools(memoryService);
  }

  @Bean
  @ConditionalOnProperty(name = "memory.backend", havingValue = "markdown", matchIfMissing = true)
  public LongTermMemoryStore markdownMemoryStore(
      @Value("${workspace.root:.sableos}") String workspaceRoot, Clock clock) {
    return new MarkdownMemoryStore(Path.of(workspaceRoot), clock);
  }

  @Bean
  @ConditionalOnProperty(name = "memory.backend", havingValue = "sqlite")
  public LongTermMemoryStore sqliteMemoryStore(MemoryEntryRepository repository, Clock clock) {
    return new SqliteMemoryStore(repository, clock);
  }

  @Bean
  @ConditionalOnProperty(name = "memory.backend", havingValue = "mem0")
  public LongTermMemoryStore mem0MemoryStore(
      RestClient.Builder builder,
      @Value("${memory.mem0.mode:platform}") String mode,
      @Value("${memory.mem0.base-url:}") String baseUrl,
      @Value("${memory.mem0.api-key:${MEM0_API_KEY:}}") String apiKey,
      @Value("${memory.mem0.user-prefix:sableos}") String userPrefix,
      Clock clock,
      MemoryReconciliationProperties reconciliationProperties) {
    return mem0Store(
        builder,
        Mem0Mode.from(mode),
        baseUrl,
        apiKey,
        userPrefix,
        clock,
        reconciliationProperties.probeAllowed());
  }

  /** 027：候选存储（JPA 实现），跨后端统一落在 SQLite / PostgreSQL。 */
  @Bean
  public MemoryCandidateStore memoryCandidateStore(MemoryCandidateRepository repository) {
    return new JpaMemoryCandidateStore(repository);
  }

  /** 027：有界后台提取执行器（虚拟线程 + 有界队列，不注册第二个 TaskDecorator）。 */
  @Bean(destroyMethod = "close")
  public MemoryExtractionExecutor memoryExtractionExecutor(MemoryExtractionProperties properties) {
    return new MemoryExtractionExecutor(properties.maxConcurrency(), properties.queueCapacity());
  }

  /** 027：终态后异步候选提取器。 */
  @Bean
  public MemoryExtractor memoryExtractor(
      MemoryCandidateStore candidateStore,
      ProviderService providerService,
      MemoryExtractionExecutor memoryExtractionExecutor,
      MemoryExtractionProperties properties,
      SensitiveDataSanitizer sanitizer,
      LlmCallRepository llmCallRepository,
      Clock clock) {
    return new LlmMemoryExtractor(
        candidateStore,
        providerService,
        memoryExtractionExecutor,
        properties,
        sanitizer,
        llmCallRepository,
        clock);
  }

  /** 027：候选审核 / 两阶段确认 / 对账 / 授权事实管理门面。 */
  @Bean
  public MemoryConfirmationService memoryConfirmationService(
      MemoryCandidateStore candidateStore,
      MemoryService memoryService,
      LongTermMemoryStore store,
      AccessAuthorizer authorizer,
      SessionManager sessionManager,
      ProfileRegistry profileRegistry,
      SensitiveDataSanitizer sanitizer,
      Clock clock) {
    return new MemoryConfirmationServiceImpl(
        candidateStore,
        memoryService,
        store,
        authorizer,
        sessionManager,
        profileRegistry,
        sanitizer,
        clock);
  }

  /** 027：启动期候选对账（受 {@code sableos.memory.reconciliation.on-startup} 控制）。 */
  @Bean
  public StartupMemoryReconciler startupMemoryReconciler(
      MemoryConfirmationService confirmationService, MemoryReconciliationProperties properties) {
    return new StartupMemoryReconciler(confirmationService, properties);
  }

  /**
   * Mem0 装配的可测内核：按形态选默认地址与鉴权头。
   *
   * <p>Platform 走 {@code Authorization: Token}（缺 key 启动即失败）；OSS 走 {@code X-API-Key} （server
   * 关鉴权时允许留空）。
   */
  static LongTermMemoryStore mem0Store(
      RestClient.Builder builder, Mem0Mode mode, String baseUrl, String apiKey, String userPrefix) {
    return mem0Store(builder, mode, baseUrl, apiKey, userPrefix, Clock.systemUTC(), true);
  }

  static LongTermMemoryStore mem0Store(
      RestClient.Builder builder,
      Mem0Mode mode,
      String baseUrl,
      String apiKey,
      String userPrefix,
      Clock clock,
      boolean probeEnabled) {
    String resolvedBaseUrl =
        baseUrl == null || baseUrl.isBlank()
            ? (mode == Mem0Mode.PLATFORM ? "https://api.mem0.ai" : "http://localhost:8888")
            : baseUrl;
    String key = apiKey == null ? "" : apiKey.trim();
    if (mode == Mem0Mode.PLATFORM && key.isEmpty()) {
      throw new IllegalStateException(
          "memory.backend=mem0 + memory.mem0.mode=platform 需要 memory.mem0.api-key（或环境变量 MEM0_API_KEY）");
    }

    RestClient.Builder configured = builder.baseUrl(resolvedBaseUrl);
    if (!key.isEmpty()) {
      configured =
          mode == Mem0Mode.PLATFORM
              ? configured.defaultHeader("Authorization", "Token " + key)
              : configured.defaultHeader("X-API-Key", key);
    }
    return new Mem0MemoryStore(configured.build(), userPrefix, mode, clock, probeEnabled);
  }
}
