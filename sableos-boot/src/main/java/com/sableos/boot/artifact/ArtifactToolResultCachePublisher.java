package com.sableos.boot.artifact;

import com.sableos.core.artifact.ArtifactCategory;
import com.sableos.core.artifact.ArtifactConflictException;
import com.sableos.core.artifact.ArtifactFileStore;
import com.sableos.core.artifact.ArtifactIds;
import com.sableos.core.artifact.ArtifactRetentionPolicy;
import com.sableos.core.artifact.PublishArtifact;
import com.sableos.core.artifact.TemporaryArtifactRegistry;
import com.sableos.core.prompt.ToolResultCachePublisher;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 019 → 034 外置缓存发布适配器。
 *
 * <p>两步走：{@link #prepare} 先把正文写进类别受管根（{@link ArtifactFileStore#publish} 会过沙箱并复核真实路径）并预分配产物
 * ID，<b>不碰数据库</b>；{@link #register} 在 019 主事务提交后登记 {@code TOOL_RESULT_CACHE} 产物。这避免了 SQLite {@code
 * IMMEDIATE} 写锁下嵌套开事务必然超时的问题。
 *
 * <p>存储键只用 019 自己的引用 ID（{@code tref_...}），不含会话正文、路径或用户输入。
 */
public final class ArtifactToolResultCachePublisher implements ToolResultCachePublisher {

  private static final Logger LOG = LoggerFactory.getLogger(ArtifactToolResultCachePublisher.class);

  private static final String CACHE_SUFFIX = ".txt";

  private final ArtifactFileStore fileStore;
  private final TemporaryArtifactRegistry registry;
  private final ArtifactRetentionPolicy policy;
  private final TransactionTemplate registrationTransaction;

  /**
   * @param fileStore 类别受管文件口
   * @param registry 临时产物登记口
   * @param policy 保留策略（取 TTL）
   * @param transactionManager 事务管理器：登记在自己的事务里做（提交后钩子内仍需显式开新事务）
   */
  public ArtifactToolResultCachePublisher(
      ArtifactFileStore fileStore,
      TemporaryArtifactRegistry registry,
      ArtifactRetentionPolicy policy,
      PlatformTransactionManager transactionManager) {
    this.fileStore = Objects.requireNonNull(fileStore, "fileStore 不能为空");
    this.registry = Objects.requireNonNull(registry, "registry 不能为空");
    this.policy = Objects.requireNonNull(policy, "policy 不能为空");
    this.registrationTransaction =
        new TransactionTemplate(
            Objects.requireNonNull(transactionManager, "transactionManager 不能为空"));
    // 提交后钩子里外层事务在 Spring 记账上仍算「活动」，不加 REQUIRES_NEW 的话这次 INSERT 不会真正提交。
    this.registrationTransaction.setPropagationBehavior(
        TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  @Override
  public Prepared prepare(PublishRequest request) {
    if (request == null
        || request.refId() == null
        || request.refId().isBlank()
        || request.runId() == null
        || request.runId().isBlank()
        || request.content() == null) {
      // 没有来源运行的产物无法参与活跃运行保护，也不该进入清理范围。
      return null;
    }
    String storageKey = request.refId() + CACHE_SUFFIX;
    byte[] bytes = request.content().getBytes(StandardCharsets.UTF_8);
    try {
      fileStore.publish(ArtifactCategory.TOOL_RESULT_CACHE, storageKey, bytes);
    } catch (RuntimeException publishFailure) {
      // 外置失败只降级为内联缓存，绝不阻断本轮对话。
      LOG.warn(
          "工具结果外置缓存写入失败: refId={} type={}",
          safe(request.refId()),
          publishFailure.getClass().getSimpleName());
      return null;
    }
    PublishArtifact draft =
        new PublishArtifact(
            ArtifactCategory.TOOL_RESULT_CACHE,
            storageKey,
            request.runId(),
            request.refId(),
            request.sessionId(),
            policy.now().plus(policy.ttl(ArtifactCategory.TOOL_RESULT_CACHE)));
    return new Prepared(
        ArtifactIds.newArtifactId(), draft, bytes.length, ArtifactIds.sha256Hex(bytes));
  }

  @Override
  public RegistrationOutcome register(Prepared prepared) {
    if (prepared == null) {
      return RegistrationOutcome.FAILED;
    }
    try {
      Boolean registered =
          registrationTransaction.execute(
              status -> {
                registry.register(prepared.draft(), prepared.artifactId());
                return Boolean.TRUE;
              });
      return Boolean.TRUE.equals(registered)
          ? RegistrationOutcome.REGISTERED
          : RegistrationOutcome.FAILED;
    } catch (ArtifactConflictException alreadyRegistered) {
      // 存储键 / ID 已被占用：文件属于既有登记，删了会破坏别人的产物。
      return RegistrationOutcome.ALREADY_EXISTS;
    } catch (RuntimeException registrationFailure) {
      LOG.warn(
          "工具结果外置缓存未登记: artifactId={} type={}",
          safe(prepared.artifactId()),
          registrationFailure.getClass().getSimpleName());
      return RegistrationOutcome.FAILED;
    }
  }

  @Override
  public void discard(Prepared prepared) {
    if (prepared == null) {
      return;
    }
    try {
      fileStore.delete(
          prepared.draft().category(),
          prepared.draft().storageKey(),
          prepared.sizeBytes(),
          prepared.sha256());
    } catch (RuntimeException cleanupFailure) {
      LOG.warn(
          "未登记的外置缓存文件清理失败: artifactId={} type={}",
          safe(prepared.artifactId()),
          cleanupFailure.getClass().getSimpleName());
    }
  }

  /** CRLF 净化（保持 replaceAll 字面形态，findsecbugs 只认这种写法）。 */
  private static String safe(String value) {
    return (value == null) ? null : value.replaceAll("[\r\n]", "_");
  }
}
