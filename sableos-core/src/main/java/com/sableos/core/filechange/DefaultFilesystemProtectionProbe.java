package com.sableos.core.filechange;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 基于 {@code FileStore.type()} 与部署者配置的保护级别探测（025）。
 *
 * <p>判定口径：
 *
 * <ul>
 *   <li>命中 {@code sableos.filechange.unprotected-paths} 前缀 → {@code UNPROTECTED}（fail-closed）；
 *   <li>网络 / 分布式 / FUSE 类文件系统 → {@code UNPROTECTED}；
 *   <li>Windows {@code ntfs} / {@code refs} → {@code FULL_LOCAL_MANDATORY}；
 *   <li>受支持的本地文件系统或 {@code extra-trusted-fs-types} → {@code FULL_LOCAL_COOPERATIVE}；
 *   <li>其余一律 {@code UNPROTECTED}（未知即拒绝，不猜）。
 * </ul>
 *
 * <p>跨进程锁探测失败由 {@code DefaultProtectedFileCommitterImpl} 在真正取锁时兜底：取锁抛异常即按 {@code UNPROTECTED} 拒绝提交。
 */
public final class DefaultFilesystemProtectionProbe implements FilesystemProtectionProbe {

  private static final Set<String> MANDATORY_TYPES = Set.of("ntfs", "refs");
  private static final Set<String> COOPERATIVE_TYPES =
      Set.of(
          "ext2",
          "ext3",
          "ext4",
          "xfs",
          "btrfs",
          "zfs",
          "tmpfs",
          "apfs",
          "hfs",
          "hfs+",
          "jfs",
          "reiserfs",
          "f2fs",
          "ufs",
          "devfs");
  private static final List<String> NETWORK_PREFIXES =
      List.of(
          "nfs",
          "cifs",
          "smb",
          "webdav",
          "davfs",
          "9p",
          "vboxsf",
          "virtiofs",
          "fuse",
          "glusterfs",
          "ceph",
          "lustre",
          "afs",
          "coda");

  private final FileChangePolicy policy;
  private final Set<String> extraTrustedTypes;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：policy 是注入的不可变策略对象，本类不暴露它、也不返回其内部集合。" + "撤销条件：新增暴露该字段的 getter。")
  public DefaultFilesystemProtectionProbe(
      FileChangePolicy policy, List<String> extraTrustedFsTypes) {
    this.policy = policy;
    this.extraTrustedTypes =
        extraTrustedFsTypes == null
            ? Set.of()
            : Set.copyOf(
                new LinkedHashSet<>(
                    extraTrustedFsTypes.stream()
                        .filter(type -> type != null && !type.isBlank())
                        .map(type -> type.toLowerCase(Locale.ROOT))
                        .toList()));
  }

  @Override
  public CommitProtectionLevel probe(Path targetOrExistingAncestor) {
    Path probeTarget = FilePaths.existingAncestor(targetOrExistingAncestor);
    if (policy != null && policy.isUnprotectedPath(probeTarget)) {
      return CommitProtectionLevel.UNPROTECTED;
    }
    String type = fileStoreType(probeTarget);
    if (type == null) {
      return CommitProtectionLevel.UNPROTECTED;
    }
    String normalized = type.toLowerCase(Locale.ROOT);
    if (isNetworkType(normalized)) {
      return CommitProtectionLevel.UNPROTECTED;
    }
    if (MANDATORY_TYPES.contains(normalized)) {
      return CommitProtectionLevel.FULL_LOCAL_MANDATORY;
    }
    if (COOPERATIVE_TYPES.contains(normalized) || extraTrustedTypes.contains(normalized)) {
      return CommitProtectionLevel.FULL_LOCAL_COOPERATIVE;
    }
    return CommitProtectionLevel.UNPROTECTED;
  }

  /** 前缀匹配：{@code nfs4} / {@code smbfs} / {@code fuse.sshfs} / {@code fuse.gcsfuse} 都算网络或 FUSE 类。 */
  private static boolean isNetworkType(String type) {
    for (String prefix : NETWORK_PREFIXES) {
      if (type.startsWith(prefix)) {
        return true;
      }
    }
    return false;
  }

  private static String fileStoreType(Path path) {
    try {
      FileStore store = Files.getFileStore(path);
      return store == null ? null : store.type();
    } catch (IOException e) {
      return null;
    }
  }
}
