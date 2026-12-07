package com.sableos.boot.artifact;

import com.sableos.core.artifact.ArtifactCategory;
import com.sableos.core.artifact.ArtifactFileStore;
import com.sableos.core.artifact.ArtifactRetentionPolicy;
import com.sableos.core.artifact.PublishArtifact;
import com.sableos.core.artifact.TemporaryArtifact;
import com.sableos.core.artifact.TemporaryArtifactRegistry;
import com.sableos.core.prompt.ToolResultCachePublisher;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 019 → 034 外置缓存发布适配器。
 *
 * <p>发布顺序与 034 契约一致：先把正文写进类别受管根（{@link ArtifactFileStore#publish} 会过沙箱并核实真实路径），再登记 {@code
 * TOOL_RESULT_CACHE} 产物；两步任一失败都返回空，由 019 退回内联缓存。
 *
 * <p>存储键只用 019 自己的引用 ID（{@code tref_...}），不含会话正文、路径或用户输入。
 */
public final class ArtifactToolResultCachePublisher implements ToolResultCachePublisher {

  private static final Logger LOG = LoggerFactory.getLogger(ArtifactToolResultCachePublisher.class);

  private static final String CACHE_SUFFIX = ".txt";

  private final ArtifactFileStore fileStore;
  private final TemporaryArtifactRegistry registry;
  private final ArtifactRetentionPolicy policy;
  private final TransactionTemplate independentRegistration;

  /**
   * @param fileStore 类别受管文件口
   * @param registry 临时产物登记口
   * @param policy 保留策略（取 TTL）
   * @param transactionManager 事务管理器：登记用独立事务，避免被 019 主链路回滚带走
   */
  public ArtifactToolResultCachePublisher(
      ArtifactFileStore fileStore,
      TemporaryArtifactRegistry registry,
      ArtifactRetentionPolicy policy,
      PlatformTransactionManager transactionManager) {
    this.fileStore = Objects.requireNonNull(fileStore, "fileStore 不能为空");
    this.registry = Objects.requireNonNull(registry, "registry 不能为空");
    this.policy = Objects.requireNonNull(policy, "policy 不能为空");
    this.independentRegistration =
        new TransactionTemplate(
            Objects.requireNonNull(transactionManager, "transactionManager 不能为空"));
    // 独立事务：019 的引用行若在后续步骤回滚，产物登记仍成立，文件不会变成清理范围外的孤儿。
    this.independentRegistration.setPropagationBehavior(
        TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  @Override
  public Optional<String> publish(PublishRequest request) {
    if (request == null
        || request.refId() == null
        || request.refId().isBlank()
        || request.runId() == null
        || request.runId().isBlank()
        || request.content() == null) {
      // 没有来源运行的产物无法参与活跃运行保护，也不该进入清理范围。
      return Optional.empty();
    }
    String storageKey = request.refId() + CACHE_SUFFIX;
    try {
      byte[] bytes = request.content().getBytes(StandardCharsets.UTF_8);
      fileStore.publish(ArtifactCategory.TOOL_RESULT_CACHE, storageKey, bytes);
      PublishArtifact draft =
          new PublishArtifact(
              ArtifactCategory.TOOL_RESULT_CACHE,
              storageKey,
              request.runId(),
              request.refId(),
              request.sessionId(),
              policy.now().plus(policy.ttl(ArtifactCategory.TOOL_RESULT_CACHE)));
      TemporaryArtifact artifact =
          independentRegistration.execute(status -> registry.register(draft));
      return artifact == null ? Optional.empty() : Optional.of(artifact.artifactId());
    } catch (RuntimeException publishFailure) {
      // 外置失败只降级为内联缓存，绝不阻断本轮对话。
      LOG.warn(
          "工具结果外置缓存未登记: refId={} type={}",
          safe(request.refId()),
          publishFailure.getClass().getSimpleName());
      return Optional.empty();
    }
  }

  /** CRLF 净化（保持 replaceAll 字面形态，findsecbugs 只认这种写法）。 */
  private static String safe(String value) {
    return (value == null) ? null : value.replaceAll("[\r\n]", "_");
  }
}
