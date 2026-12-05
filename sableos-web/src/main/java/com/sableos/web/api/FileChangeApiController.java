package com.sableos.web.api;

import com.sableos.core.filechange.FileChangePreview;
import com.sableos.core.filechange.FileChangePreviewItem;
import com.sableos.core.filechange.FileChangeRecord;
import com.sableos.core.filechange.FileRollbackService;
import com.sableos.core.filechange.RollbackItemResult;
import com.sableos.core.filechange.RollbackReport;
import com.sableos.core.filechange.UncoveredChangeNotice;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalContext;
import com.sableos.web.api.dto.FileChangePreviewItemView;
import com.sableos.web.api.dto.FileChangePreviewView;
import com.sableos.web.api.dto.FileChangeView;
import com.sableos.web.api.dto.RollbackItemView;
import com.sableos.web.api.dto.RollbackReportView;
import com.sableos.web.api.dto.RollbackRequest;
import com.sableos.web.api.dto.UncoveredChangeNoticeView;
import com.sableos.web.common.ApiResponse;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 按运行的文件变更查询、只读预览与确认归属回退（025）。
 *
 * <p>鉴权全部交给 {@link FileRollbackService}：预览走 018 Run {@code READ}，回退走 {@code CANCEL}（运行发起人）， 缺身份
 * 401、越权 403、运行不存在 404。
 */
@RestController
@RequestMapping("/api/v1/runs/{runId}/file-changes")
@SuppressFBWarnings(
    value = {"SPRING_ENDPOINT", "EI_EXPOSE_REP2"},
    justification =
        "这些端点由 FileRollbackService 内部调用 AccessAuthorizer 做 018 运行级鉴权，未认证 401、越权 403。"
            + "注入的 FileRollbackService 与 AccessAuthorizer 是协作者，本类不把它们返回给调用方。")
public class FileChangeApiController {

  private final FileRollbackService rollbackService;
  private final AccessAuthorizer accessAuthorizer;

  public FileChangeApiController(
      FileRollbackService rollbackService, AccessAuthorizer accessAuthorizer) {
    this.rollbackService = rollbackService;
    this.accessAuthorizer = accessAuthorizer;
  }

  /** 按 {@code changeSeq} 升序返回该运行的变更清单。 */
  @GetMapping
  public ApiResponse<List<FileChangeView>> list(@PathVariable String runId) {
    Principal principal = accessAuthorizer.requireAuthenticated(PrincipalContext.currentOrNull());
    List<FileChangeView> views =
        rollbackService.listChanges(runId, principal).stream()
            .map(FileChangeApiController::toView)
            .toList();
    return ApiResponse.ok(views);
  }

  /** 只读预览：磁盘当前版本匹配状态 + Shell / 外部未覆盖提示。零磁盘修改。 */
  @GetMapping("/preview")
  public ApiResponse<FileChangePreviewView> preview(@PathVariable String runId) {
    Principal principal = accessAuthorizer.requireAuthenticated(PrincipalContext.currentOrNull());
    FileChangePreview preview = rollbackService.preview(runId, principal);
    List<FileChangePreviewItemView> items =
        preview.confirmedChanges().stream().map(FileChangeApiController::toItemView).toList();
    return ApiResponse.ok(
        new FileChangePreviewView(
            preview.runId(),
            preview.sessionId(),
            items,
            preview.uncoveredNotices().stream().map(FileChangeApiController::toNoticeView).toList(),
            preview.rollbackableCount(),
            preview.conflictedCount(),
            preview.uncoveredCount()));
  }

  /**
   * 确认归属回退。{@code changeIds} 为空表示全部 {@code CONFIRMED} 记录；部分冲突不阻断其他可恢复文件。
   *
   * @return 逐条结果报告（恒 200）。单条被沙箱 / 文件系统阻断只体现在该条的 {@code outcome} 上，不整体 409；只有鉴权（401 / 403）、
   *     运行不存在（404）与 {@code changeIds} 越出该运行（400）才是错误状态
   */
  @PostMapping("/rollback")
  public ApiResponse<RollbackReportView> rollback(
      @PathVariable String runId, @RequestBody(required = false) RollbackRequest request) {
    Principal principal = accessAuthorizer.requireAuthenticated(PrincipalContext.currentOrNull());
    List<String> changeIds = request == null ? List.of() : request.changeIds();
    RollbackReport report = rollbackService.rollback(runId, changeIds, principal);
    return ApiResponse.ok(
        new RollbackReportView(
            report.runId(),
            report.rollbackTraceId(),
            report.operatorPrincipalId(),
            report.executedAt(),
            report.results().stream().map(FileChangeApiController::toItemView).toList(),
            report.uncoveredNotices().stream().map(FileChangeApiController::toNoticeView).toList(),
            report.restoredCount(),
            report.conflictCount(),
            report.blockedCount(),
            report.skippedCount()));
  }

  private static FileChangeView toView(FileChangeRecord record) {
    return new FileChangeView(
        record.changeId(),
        record.runId(),
        record.sessionId(),
        record.workspaceId(),
        record.toolCallId(),
        record.toolName(),
        record.operationType().name(),
        record.attribution().name(),
        record.changeSeq(),
        record.requestedPath(),
        record.resolvedRealPath(),
        record.preVersion().hashOrAbsent(),
        record.postVersion().hashOrAbsent(),
        record.diffSha256(),
        record.diffPreview(),
        record.approvalInteractionId(),
        record.snapshotArtifactId(),
        record.protectionLevel().name(),
        record.rollbackStatus().name(),
        record.rollbackConflictReason(),
        record.rollbackActualHash(),
        record.rolledBackBy(),
        record.rolledBackAt(),
        record.traceId(),
        record.createdAt());
  }

  private static FileChangePreviewItemView toItemView(FileChangePreviewItem item) {
    return new FileChangePreviewItemView(
        toView(item.record()),
        item.currentVersionMatchesPost(),
        item.currentDiskHash(),
        item.rollbackEligible(),
        item.ineligibleReason());
  }

  private static RollbackItemView toItemView(RollbackItemResult result) {
    return new RollbackItemView(
        result.changeId(),
        result.resolvedRealPath(),
        result.outcome().name(),
        result.expectedPostVersionHash(),
        result.actualCurrentVersionHash(),
        result.restoredVersionHash(),
        result.detail());
  }

  private static UncoveredChangeNoticeView toNoticeView(UncoveredChangeNotice notice) {
    return new UncoveredChangeNoticeView(
        notice.source(), notice.toolCallId(), notice.summary(), notice.attribution().name());
  }
}
