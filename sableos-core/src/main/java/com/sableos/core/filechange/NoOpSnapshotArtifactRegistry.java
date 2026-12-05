package com.sableos.core.filechange;

/**
 * {@link SnapshotArtifactRegistry} 的默认实现（025）：不治理保留期，快照以磁盘文件为真相。
 *
 * <p>034 的保留期治理落地后由适配器替换本实现；替换前 025 的提交与回退链路不依赖 034 也能完整工作。
 */
public final class NoOpSnapshotArtifactRegistry implements SnapshotArtifactRegistry {

  @Override
  public String register(SnapshotPublish publish) {
    return publish.artifactId();
  }

  @Override
  public SnapshotAcquisition acquire(String artifactId, SnapshotReference reference) {
    return new SnapshotAcquisition(true, null);
  }

  @Override
  public void release(String artifactId, SnapshotReference reference) {
    // 无保留期治理，无需释放
  }
}
