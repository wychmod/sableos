package com.sableos.core.filechange;

import java.util.Optional;

/**
 * 022 审批绑定三元组（025）：在临界区锁内与当前实路径、当前文件基准版本及重算 diff 摘要逐一比对。
 *
 * @param interactionId 022 审批请求 ID
 * @param approvedRealPath 批准时展示给用户的规范真实路径
 * @param approvedPreVersionHash 批准时的基准版本哈希（新建文件为 {@link FileVersion#ABSENT_HASH}）
 * @param approvedDiffSha256 批准时展示的变更摘要指纹
 */
public record ApprovalBinding(
    String interactionId,
    String approvedRealPath,
    String approvedPreVersionHash,
    String approvedDiffSha256) {

  private static final String TOKEN_PREFIX = "file:";
  private static final char PATH_SEPARATOR = '@';
  private static final char DIFF_SEPARATOR = '#';

  /** 规范目标版本绑定串：{@code file:<resolvedRealPath>@<preVersionHash>#<diffSha256>}。 */
  public String toTargetVersionToken() {
    return TOKEN_PREFIX
        + approvedRealPath
        + PATH_SEPARATOR
        + approvedPreVersionHash
        + DIFF_SEPARATOR
        + approvedDiffSha256;
  }

  /**
   * 从 022 的 {@code targetVersion} 反解出文件绑定；非文件工具的 {@code targetVersion}（如 {@code args:...}）返回空。
   *
   * <p>用 {@code lastIndexOf} 定位分隔符：真实路径本身可能含 {@code @} 或 {@code #}。
   */
  public static Optional<ApprovalBinding> fromTargetVersionToken(
      String interactionId, String token) {
    if (token == null || !token.startsWith(TOKEN_PREFIX)) {
      return Optional.empty();
    }
    String rest = token.substring(TOKEN_PREFIX.length());
    int diffAt = rest.lastIndexOf(DIFF_SEPARATOR);
    int pathAt = diffAt < 0 ? -1 : rest.lastIndexOf(PATH_SEPARATOR, diffAt);
    if (pathAt <= 0 || diffAt <= pathAt + 1) {
      return Optional.empty();
    }
    return Optional.of(
        new ApprovalBinding(
            interactionId,
            rest.substring(0, pathAt),
            rest.substring(pathAt + 1, diffAt),
            rest.substring(diffAt + 1)));
  }
}
