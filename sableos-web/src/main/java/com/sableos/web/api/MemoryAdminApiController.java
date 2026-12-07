package com.sableos.web.api;

import com.sableos.core.memory.CandidateStatus;
import com.sableos.core.memory.MemoryCandidate;
import com.sableos.core.memory.MemoryCategory;
import com.sableos.core.memory.MemoryConfirmationService;
import com.sableos.core.memory.MemoryEntryRecord;
import com.sableos.core.memory.MemoryFactScope;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalContext;
import com.sableos.web.api.dto.ApproveCandidateRequest;
import com.sableos.web.api.dto.CreateMemoryEntryRequest;
import com.sableos.web.api.dto.MemoryCandidateView;
import com.sableos.web.api.dto.MemoryEntryView;
import com.sableos.web.api.dto.RejectCandidateRequest;
import com.sableos.web.common.ApiResponse;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 记忆候选审核与授权事实管理门面（027）。
 *
 * <p>薄门面：只做参数解析与 DTO 映射，全部鉴权（401 / 403）、Agent 隔离（404）与状态冲突（409）判定都在 {@link
 * MemoryConfirmationService} 内完成，响应固定 5 字段 {@link ApiResponse} 信封。
 */
@RestController
@RequestMapping("/api/v1/agents")
@Tag(name = "Memory Admin", description = "长期记忆候选审核、对账与授权作废（027）")
@SuppressFBWarnings(
    value = "SPRING_ENDPOINT",
    justification =
        "核心阶段 Web 层无认证是既定前提（技术方案 §7.5）；本组端点自身先过 018 " + "AccessAuthorizer（401 / 403），暴露面另由部署方式兜底。")
public class MemoryAdminApiController {

  private static final Logger LOG = LoggerFactory.getLogger(MemoryAdminApiController.class);

  private static final int DEFAULT_LIMIT = 50;
  private static final int MAX_LIMIT = 200;

  private final MemoryConfirmationService confirmationService;

  public MemoryAdminApiController(MemoryConfirmationService confirmationService) {
    this.confirmationService = confirmationService;
  }

  /** 候选列表：支持 status / limit 过滤；逐条按源会话可见性过滤。 */
  @Operation(summary = "列出记忆候选")
  @GetMapping("/{name}/memory/candidates")
  public ApiResponse<List<MemoryCandidateView>> listCandidates(
      @PathVariable String name,
      @RequestParam(required = false) String status,
      @RequestParam(required = false) Integer limit) {
    Principal principal = PrincipalContext.current();
    int effectiveLimit = limit == null ? DEFAULT_LIMIT : Math.max(1, Math.min(limit, MAX_LIMIT));
    CandidateStatus statusFilter = parseStatus(status);
    List<MemoryCandidate> candidates =
        confirmationService.listVisibleCandidates(principal, name, statusFilter, effectiveLimit);
    return ApiResponse.ok(candidates.stream().map(MemoryCandidateView::from).toList());
  }

  /** 批准候选：必须显式 scope；幂等 / 两阶段 / 防重复由服务层保证。 */
  @Operation(summary = "批准记忆候选")
  @PostMapping("/{name}/memory/candidates/{candidateId}/approve")
  public ApiResponse<MemoryCandidateView> approve(
      @PathVariable String name,
      @PathVariable String candidateId,
      @RequestBody(required = false) ApproveCandidateRequest request) {
    Principal principal = PrincipalContext.current();
    ApproveCandidateRequest body =
        request == null ? new ApproveCandidateRequest(null, null, null, null) : request;
    MemoryFactScope scope = requireScope(body.scope());
    MemoryCategory category = parseCategory(body.category());
    MemoryCandidate candidate =
        confirmationService.approve(
            principal,
            new MemoryConfirmationService.ApproveCommand(
                name, candidateId, scope, body.content(), category, body.expiresAt()));
    return ApiResponse.ok(MemoryCandidateView.from(candidate));
  }

  /** 拒绝候选：零后端写入，重复拒绝幂等返回。 */
  @Operation(summary = "拒绝记忆候选")
  @PostMapping("/{name}/memory/candidates/{candidateId}/reject")
  public ApiResponse<MemoryCandidateView> reject(
      @PathVariable String name,
      @PathVariable String candidateId,
      @RequestBody(required = false) RejectCandidateRequest request) {
    Principal principal = PrincipalContext.current();
    String reason = request == null ? null : request.reason();
    MemoryCandidate candidate =
        confirmationService.reject(
            principal, new MemoryConfirmationService.RejectCommand(name, candidateId, reason));
    return ApiResponse.ok(MemoryCandidateView.from(candidate));
  }

  /** 显式触发对账：按探针三态收敛或安全重试，无法确认则保留待对账。 */
  @Operation(summary = "对账待确认候选")
  @PostMapping("/{name}/memory/candidates/{candidateId}/reconcile")
  public ApiResponse<MemoryCandidateView> reconcile(
      @PathVariable String name, @PathVariable String candidateId) {
    Principal principal = PrincipalContext.current();
    return ApiResponse.ok(
        MemoryCandidateView.from(confirmationService.reconcile(principal, name, candidateId)));
  }

  /**
   * 列出目标 Agent 下的结构化长期记忆条目（只读）。
   *
   * <p>复用的 {@link MemoryConfirmationService#listEntries} 已在服务层完成 018 认证（401）、Agent 对象级管理权（403）与
   * Agent 隔离 （404），本端点只做参数解析与视图映射。{@code includeInvalidated=true} 时连已作废条目一并返回；已过期事实的 {@code
   * expired} 标记由 {@link MemoryEntryView#from} 按当前时刻判定。
   */
  @Operation(summary = "列出长期记忆条目", description = "默认排除已作废条目；includeInvalidated=true 时一并返回")
  @GetMapping("/{name}/memory/entries")
  public ApiResponse<List<MemoryEntryView>> listEntries(
      @PathVariable String name,
      @RequestParam(name = "includeInvalidated", required = false, defaultValue = "false")
          boolean includeInvalidated) {
    Principal principal = PrincipalContext.current();
    Instant now = Instant.now();
    List<MemoryEntryView> entries =
        confirmationService.listEntries(principal, name, includeInvalidated).stream()
            .map(record -> MemoryEntryView.from(record, now))
            .toList();
    LOG.info(
        "列出长期记忆条目：agent={} includeInvalidated={} count={}",
        name.replaceAll("[\r\n]", "_"),
        includeInvalidated,
        entries.size());
    return ApiResponse.ok(entries);
  }

  /** 授权手工写入一条带分类 / 有效期的长期记忆。 */
  @Operation(summary = "授权写入长期记忆条目")
  @PostMapping("/{name}/memory/entries")
  public ApiResponse<MemoryEntryView> createEntry(
      @PathVariable String name, @RequestBody CreateMemoryEntryRequest request) {
    if (request == null) {
      throw new IllegalArgumentException("请求体不能为空");
    }
    Principal principal = PrincipalContext.current();
    MemoryFactScope scope = requireScope(request.scope());
    MemoryCategory category = parseCategory(request.category());
    MemoryEntryRecord record =
        confirmationService.createEntry(
            principal,
            new MemoryConfirmationService.CreateEntryCommand(
                name, scope, request.content(), category, request.expiresAt()));
    // 用户可控字符串入日志前必须就地净化（findsecbugs 只认字面量 replaceAll 形态）。
    LOG.info(
        "创建长期记忆条目：agent={} entryId={}",
        name.replaceAll("[\r\n]", "_"),
        String.valueOf(record.entryId()).replaceAll("[\r\n]", "_"));
    return ApiResponse.ok(MemoryEntryView.from(record, Instant.now()));
  }

  /** 授权作废本 Agent 下指定条目；越权 403，跨 Agent 或不存在 404。 */
  @Operation(summary = "作废长期记忆条目")
  @DeleteMapping("/{name}/memory/entries/{entryId}")
  public ApiResponse<Void> invalidateEntry(
      @PathVariable String name, @PathVariable String entryId) {
    Principal principal = PrincipalContext.current();
    confirmationService.invalidateEntry(principal, name, entryId);
    LOG.info(
        "作废长期记忆条目：agent={} entryId={}",
        name.replaceAll("[\r\n]", "_"),
        entryId.replaceAll("[\r\n]", "_"));
    return ApiResponse.ok(null);
  }

  private static MemoryFactScope requireScope(String scope) {
    if (scope == null || scope.isBlank()) {
      throw new IllegalArgumentException("scope 必填，仅接受 CORE 或 ARCHIVAL");
    }
    try {
      return MemoryFactScope.valueOf(scope.strip().toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException invalid) {
      throw new IllegalArgumentException("scope 仅接受 CORE 或 ARCHIVAL");
    }
  }

  private static MemoryCategory parseCategory(String category) {
    if (category == null || category.isBlank()) {
      return null;
    }
    try {
      return MemoryCategory.valueOf(category.strip().toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException invalid) {
      throw new IllegalArgumentException("category 取值非法");
    }
  }

  private static CandidateStatus parseStatus(String status) {
    if (status == null || status.isBlank()) {
      return null;
    }
    try {
      return CandidateStatus.valueOf(status.strip().toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException invalid) {
      throw new IllegalArgumentException("status 取值非法");
    }
  }
}
