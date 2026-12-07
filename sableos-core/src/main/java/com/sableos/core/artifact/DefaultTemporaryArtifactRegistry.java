package com.sableos.core.artifact;

import java.io.InputStream;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * {@link TemporaryArtifactRegistry} 的默认实现（034 / FR-001、FR-003、FR-006）。
 *
 * <p>登记顺序固定：先核实受管文件身份，再落登记行（不写保护引用）；ID 只在事务提交后返回。活跃来源运行由 {@link ArtifactSourceRunLookup}
 * 实时判定，读取引用一律经 {@code protect} 门禁、{@code close()} 释放。
 */
public final class DefaultTemporaryArtifactRegistry implements TemporaryArtifactRegistry {

  private final ArtifactStore store;
  private final ArtifactFileStore fileStore;
  private final String workspaceKey;
  private final Clock clock;

  public DefaultTemporaryArtifactRegistry(
      ArtifactStore store, ArtifactFileStore fileStore, String workspaceKey, Clock clock) {
    this.store = Objects.requireNonNull(store, "store 不能为空");
    this.fileStore = Objects.requireNonNull(fileStore, "fileStore 不能为空");
    if (workspaceKey == null || workspaceKey.isBlank()) {
      throw new IllegalArgumentException("workspaceKey 不能为空");
    }
    this.workspaceKey = workspaceKey;
    this.clock = clock == null ? Clock.systemUTC() : clock;
  }

  @Override
  public TemporaryArtifact register(PublishArtifact publishArtifact) {
    return register(publishArtifact, ArtifactIds.newArtifactId());
  }

  @Override
  public TemporaryArtifact register(PublishArtifact publishArtifact, String artifactId) {
    Objects.requireNonNull(publishArtifact, "publishArtifact 不能为空");
    if (publishArtifact.category() == null) {
      throw new IllegalArgumentException("产物类别不能为空");
    }
    if (publishArtifact.storageKey() == null || publishArtifact.storageKey().isBlank()) {
      throw new IllegalArgumentException("存储键不能为空");
    }
    if (publishArtifact.sourceRunId() == null || publishArtifact.sourceRunId().isBlank()) {
      throw new IllegalArgumentException("来源运行不能为空");
    }
    ArtifactFileStore.FileFingerprint fingerprint =
        fileStore.inspect(publishArtifact.category(), publishArtifact.storageKey());
    Instant now = Instant.now(clock);
    if (artifactId == null || artifactId.isBlank()) {
      throw new IllegalArgumentException("产物 ID 不能为空");
    }
    TemporaryArtifact draft =
        new TemporaryArtifact(
            artifactId,
            workspaceKey,
            publishArtifact.category(),
            publishArtifact.storageKey(),
            publishArtifact.sourceRunId(),
            publishArtifact.sourceObjectId(),
            publishArtifact.sourceSessionId(),
            fingerprint.sizeBytes(),
            fingerprint.sha256(),
            fingerprint.storageFingerprint(),
            now,
            publishArtifact.retainUntil(),
            publishArtifact.retainUntil() == null ? null : "PRODUCER_EXTENDED",
            ArtifactStatus.ACTIVE,
            ArtifactObjectState.PRESENT,
            0L,
            null,
            null);
    // 登记不写 ACTIVE_RUN 保护引用：活跃来源运行由 ArtifactSourceRunLookup 在每次资格判定时实时核实。
    // 若在登记时落一条永久引用，清理资格将永远被它挡住（产物恒 RETAINED）。
    return store.insert(draft, List.of());
  }

  @Override
  public ArtifactAvailability availability(String artifactId) {
    if (artifactId == null || artifactId.isBlank()) {
      return ArtifactAvailability.UNAVAILABLE;
    }
    return store
        .find(artifactId)
        .map(TemporaryArtifact::availability)
        .orElse(ArtifactAvailability.UNAVAILABLE);
  }

  @Override
  public ArtifactAcquisition acquire(String artifactId, ArtifactReference reference) {
    Objects.requireNonNull(reference, "reference 不能为空");
    ArtifactStore.ProtectResult result = store.protect(artifactId, reference, Instant.now(clock));
    if (!result.referencePersisted()) {
      return new ArtifactAcquisition(result.availability(), null);
    }
    return new ArtifactAcquisition(
        ArtifactAvailability.AVAILABLE, new ReleaseOnCloseLease(artifactId, reference));
  }

  @Override
  public ArtifactAvailability protect(String artifactId, ArtifactReference reference) {
    Objects.requireNonNull(reference, "reference 不能为空");
    return store.protect(artifactId, reference, Instant.now(clock)).availability();
  }

  @Override
  public void releaseProtection(String artifactId, ArtifactReference reference) {
    if (artifactId == null || artifactId.isBlank() || reference == null) {
      return;
    }
    store.release(artifactId, reference);
  }

  @Override
  public boolean extendRetention(String artifactId, Instant retainUntil, String reasonCode) {
    if (artifactId == null || artifactId.isBlank() || retainUntil == null) {
      return false;
    }
    return store.extend(artifactId, retainUntil, reasonCode, Instant.now(clock));
  }

  /** 读取租约：每次 {@code openStream()} 重新核实文件身份；关闭时释放保护引用（可重复关闭）。 */
  private final class ReleaseOnCloseLease implements ArtifactLease {

    private final String artifactId;
    private final ArtifactReference reference;
    private volatile boolean closed;

    private ReleaseOnCloseLease(String artifactId, ArtifactReference reference) {
      this.artifactId = artifactId;
      this.reference = reference;
    }

    @Override
    public InputStream openStream() {
      if (closed) {
        throw new ArtifactStorageException("读取租约已关闭");
      }
      TemporaryArtifact artifact =
          store.find(artifactId).orElseThrow(() -> new ArtifactStorageException("产物未登记或不在当前工作区"));
      return fileStore.open(artifact.category(), artifact.storageKey(), artifact.sizeBytes());
    }

    @Override
    public void close() {
      if (closed) {
        return;
      }
      closed = true;
      store.release(artifactId, reference);
    }
  }

  /** 供 019 回查用的便捷读取口：取得租约、读全文、立即释放。 */
  public Optional<String> readText(String artifactId, ArtifactReference reference) {
    ArtifactAcquisition acquisition = acquire(artifactId, reference);
    if (acquisition.lease() == null) {
      return Optional.empty();
    }
    try (ArtifactLease lease = acquisition.lease()) {
      return Optional.of(ArtifactIds.readText(lease.openStream()));
    } catch (ArtifactStorageException | java.io.IOException unreadable) {
      return Optional.empty();
    }
  }

  /** 当前工作区标识。 */
  public String workspaceKey() {
    return workspaceKey;
  }
}
