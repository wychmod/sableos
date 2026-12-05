package com.sableos.boot.filechange;

import com.sableos.core.filechange.OversizedSnapshotBehavior;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 025 文件编辑保护的配置（{@code sableos.filechange.*}）。
 *
 * <p>键清单见 {@code specs/025-safe-file-changes/contracts/filechange-api.md} 的配置表。默认 {@code
 * interactive-write-requires-read=true}：交互模式下覆写存量文件必须先 {@code read_file}。
 */
@ConfigurationProperties(prefix = "sableos.filechange")
@SuppressFBWarnings(
    value = "EI_EXPOSE_REP",
    justification = "确认误报：getter 返回的集合在 setter 里已折成不可变副本，调用方改不动内部状态。" + "撤销条件：新增返回可变内部集合的 getter。")
public class FileChangeProperties {

  private boolean enabled = true;
  private boolean interactiveWriteRequiresRead = true;
  private List<String> unattendedOverwritePaths = new ArrayList<>();
  private List<String> versionCheckedGeneratedPaths = new ArrayList<>();
  private List<String> unprotectedPaths = new ArrayList<>();
  private List<String> extraTrustedFsTypes = new ArrayList<>();
  private String snapshotsRoot;
  private String locksRoot;
  private String workspacesRoot;
  private long maxSnapshotBytes = 10_485_760L;
  private OversizedSnapshotBehavior oversizedSnapshotBehavior =
      OversizedSnapshotBehavior.SKIP_SNAPSHOT_NON_ROLLBACKABLE;
  private int maxDiffPreviewBytes = 8192;
  private int maxTrackedVersionsPerSession = 1024;
  private GitWorktree gitWorktree = new GitWorktree();

  public boolean isEnabled() {
    return enabled;
  }

  public void setEnabled(boolean enabled) {
    this.enabled = enabled;
  }

  public boolean isInteractiveWriteRequiresRead() {
    return interactiveWriteRequiresRead;
  }

  public void setInteractiveWriteRequiresRead(boolean interactiveWriteRequiresRead) {
    this.interactiveWriteRequiresRead = interactiveWriteRequiresRead;
  }

  public List<String> getUnattendedOverwritePaths() {
    return Collections.unmodifiableList(new ArrayList<>(unattendedOverwritePaths));
  }

  public void setUnattendedOverwritePaths(List<String> unattendedOverwritePaths) {
    this.unattendedOverwritePaths =
        unattendedOverwritePaths == null
            ? new ArrayList<>()
            : new ArrayList<>(unattendedOverwritePaths);
  }

  public List<String> getVersionCheckedGeneratedPaths() {
    return Collections.unmodifiableList(new ArrayList<>(versionCheckedGeneratedPaths));
  }

  public void setVersionCheckedGeneratedPaths(List<String> versionCheckedGeneratedPaths) {
    this.versionCheckedGeneratedPaths =
        versionCheckedGeneratedPaths == null
            ? new ArrayList<>()
            : new ArrayList<>(versionCheckedGeneratedPaths);
  }

  public List<String> getUnprotectedPaths() {
    return Collections.unmodifiableList(new ArrayList<>(unprotectedPaths));
  }

  public void setUnprotectedPaths(List<String> unprotectedPaths) {
    this.unprotectedPaths =
        unprotectedPaths == null ? new ArrayList<>() : new ArrayList<>(unprotectedPaths);
  }

  public List<String> getExtraTrustedFsTypes() {
    return Collections.unmodifiableList(new ArrayList<>(extraTrustedFsTypes));
  }

  public void setExtraTrustedFsTypes(List<String> extraTrustedFsTypes) {
    this.extraTrustedFsTypes =
        extraTrustedFsTypes == null ? new ArrayList<>() : new ArrayList<>(extraTrustedFsTypes);
  }

  public String getSnapshotsRoot() {
    return snapshotsRoot;
  }

  public void setSnapshotsRoot(String snapshotsRoot) {
    this.snapshotsRoot = snapshotsRoot;
  }

  public String getLocksRoot() {
    return locksRoot;
  }

  public void setLocksRoot(String locksRoot) {
    this.locksRoot = locksRoot;
  }

  public String getWorkspacesRoot() {
    return workspacesRoot;
  }

  public void setWorkspacesRoot(String workspacesRoot) {
    this.workspacesRoot = workspacesRoot;
  }

  public long getMaxSnapshotBytes() {
    return maxSnapshotBytes;
  }

  public void setMaxSnapshotBytes(long maxSnapshotBytes) {
    this.maxSnapshotBytes = maxSnapshotBytes;
  }

  public OversizedSnapshotBehavior getOversizedSnapshotBehavior() {
    return oversizedSnapshotBehavior;
  }

  public void setOversizedSnapshotBehavior(OversizedSnapshotBehavior oversizedSnapshotBehavior) {
    this.oversizedSnapshotBehavior =
        oversizedSnapshotBehavior == null
            ? OversizedSnapshotBehavior.SKIP_SNAPSHOT_NON_ROLLBACKABLE
            : oversizedSnapshotBehavior;
  }

  public int getMaxDiffPreviewBytes() {
    return maxDiffPreviewBytes;
  }

  public void setMaxDiffPreviewBytes(int maxDiffPreviewBytes) {
    this.maxDiffPreviewBytes = maxDiffPreviewBytes;
  }

  public int getMaxTrackedVersionsPerSession() {
    return maxTrackedVersionsPerSession;
  }

  public void setMaxTrackedVersionsPerSession(int maxTrackedVersionsPerSession) {
    this.maxTrackedVersionsPerSession = maxTrackedVersionsPerSession;
  }

  /** 条件式 Git worktree 子配置。 */
  public GitWorktree getGitWorktree() {
    return gitWorktree;
  }

  public void setGitWorktree(GitWorktree gitWorktree) {
    this.gitWorktree = gitWorktree == null ? new GitWorktree() : gitWorktree;
  }

  /** Git worktree 子配置。 */
  public static class GitWorktree {

    private boolean enabled;
    private Duration commandTimeout = Duration.ofSeconds(30);
    private String branchPrefix = "sableos/task-";
    private List<String> allowedRepoRoots = new ArrayList<>();

    public boolean isEnabled() {
      return enabled;
    }

    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }

    public Duration getCommandTimeout() {
      return commandTimeout;
    }

    public void setCommandTimeout(Duration commandTimeout) {
      this.commandTimeout = commandTimeout == null ? Duration.ofSeconds(30) : commandTimeout;
    }

    public String getBranchPrefix() {
      return branchPrefix;
    }

    public void setBranchPrefix(String branchPrefix) {
      this.branchPrefix =
          branchPrefix == null || branchPrefix.isBlank() ? "sableos/task-" : branchPrefix;
    }

    /** 允许作为源仓库的根目录白名单；空列表 = 全部拒绝（fail-closed）。 */
    public List<String> getAllowedRepoRoots() {
      return Collections.unmodifiableList(new ArrayList<>(allowedRepoRoots));
    }

    public void setAllowedRepoRoots(List<String> allowedRepoRoots) {
      this.allowedRepoRoots =
          allowedRepoRoots == null ? new ArrayList<>() : new ArrayList<>(allowedRepoRoots);
    }
  }
}
