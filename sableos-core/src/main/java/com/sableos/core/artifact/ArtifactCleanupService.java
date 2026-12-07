package com.sableos.core.artifact;

import com.sableos.core.security.Principal;
import java.util.Optional;

/**
 * 清理管理端口（契约 §1、`cleanup-admin-api.md`）。
 *
 * <p>每个入口先按 018 校验可信身份与全工作区管理权限；Agent 范围权限、匿名档与请求参数都不能授予该权限。
 */
public interface ArtifactCleanupService {

  /** 只读预览；不产生文件写入、删除资格或审计行。 */
  ArtifactPreview preview(ArtifactPreviewQuery query, Principal principal);

  /**
   * 提交一个显式清理批次并异步执行。
   *
   * <p>同主体同幂等键且选择摘要一致时重放原批次；摘要不同抛 {@link ArtifactConflictException}（409）。
   *
   * @return 新批次（{@code replay=false}）或原批次当前视图（{@code replay=true}）
   */
  CleanupSubmitResult submit(
      CleanupSelection selection, String idempotencyKey, Principal principal);

  /** 按 ID 查询批次；不在当前工作区返回空。 */
  Optional<CleanupRun> getRun(String cleanupRunId, Principal principal);
}
