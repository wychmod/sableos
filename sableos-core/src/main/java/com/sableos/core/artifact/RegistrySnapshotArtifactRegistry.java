package com.sableos.core.artifact;

import com.sableos.core.filechange.SnapshotArtifactRegistry;
import java.nio.file.Path;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 025 窄端口的 034 适配器：把写前快照登记进临时产物治理，回退申请走同一套保护引用门禁。
 *
 * <p><b>失败不阻断写入</b>：登记失败（文件不可核实、存储键冲突）只记告警并返回 025 自己生成的 ID——快照仍以磁盘为真相， 025
 * 的提交与回退按原语义继续工作；未登记的旧快照不进入清理范围。
 */
public final class RegistrySnapshotArtifactRegistry implements SnapshotArtifactRegistry {

  private static final Logger LOG = LoggerFactory.getLogger(RegistrySnapshotArtifactRegistry.class);

  private final DefaultTemporaryArtifactRegistry registry;
  private final Path snapshotsRoot;

  public RegistrySnapshotArtifactRegistry(
      DefaultTemporaryArtifactRegistry registry, Path snapshotsRoot) {
    this.registry = Objects.requireNonNull(registry, "registry 不能为空");
    this.snapshotsRoot =
        Objects.requireNonNull(snapshotsRoot, "snapshotsRoot 不能为空").toAbsolutePath().normalize();
  }

  @Override
  public String register(SnapshotPublish publish) {
    Path snapshot = Path.of(publish.storagePath()).toAbsolutePath().normalize();
    if (!snapshot.startsWith(snapshotsRoot)) {
      LOG.warn("写前快照不在受管根内，跳过 034 登记");
      return null;
    }
    String storageKey = snapshotsRoot.relativize(snapshot).toString().replace('\\', '/');
    try {
      TemporaryArtifact registered =
          registry.register(
              new PublishArtifact(
                  ArtifactCategory.TASK_SNAPSHOT,
                  storageKey,
                  publish.runId(),
                  publish.artifactId(),
                  publish.sessionId(),
                  publish.retainUntil()));
      return registered.artifactId();
    } catch (RuntimeException registrationFailure) {
      LOG.warn(
          "写前快照未登记到临时产物治理: runId={} reason={}",
          safe(publish.runId()),
          registrationFailure.getClass().getSimpleName());
      // 返回 null 明确「未登记」：登记失败的快照不进入清理范围，回退按 025 原语义直读文件。
      return null;
    }
  }

  /** CRLF 净化（保持 replaceAll 字面形态，findsecbugs 只认这种写法）。 */
  private static String safe(String value) {
    return (value == null) ? null : value.replaceAll("[\r\n]", "_");
  }

  @Override
  public SnapshotAcquisition acquire(String artifactId, SnapshotReference reference) {
    ArtifactAvailability availability =
        registry.protect(
            artifactId,
            new ArtifactReference(
                ReferenceKind.ROLLBACK, reference.referenceId(), reference.ownerId()));
    return new SnapshotAcquisition(
        availability == ArtifactAvailability.AVAILABLE, availability.name());
  }

  @Override
  public void release(String artifactId, SnapshotReference reference) {
    registry.releaseProtection(
        artifactId,
        new ArtifactReference(
            ReferenceKind.ROLLBACK, reference.referenceId(), reference.ownerId()));
  }
}
