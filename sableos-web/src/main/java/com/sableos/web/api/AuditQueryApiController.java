package com.sableos.web.api;

import com.sableos.core.run.RunAuditReader;
import com.sableos.core.run.SessionAuditReader;
import com.sableos.core.run.SessionAuditReader.AuditPage;
import com.sableos.core.run.SessionAuditReader.AuditQuery;
import com.sableos.core.run.SessionAuditReader.AuditSlice;
import com.sableos.core.run.SessionAuditReader.AuditUsage;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalContext;
import com.sableos.core.security.SessionAction;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.web.api.dto.AuditUsageView;
import com.sableos.web.api.dto.LlmCallAuditSliceView;
import com.sableos.web.api.dto.LlmCallAuditView;
import com.sableos.web.api.dto.SessionAuditView;
import com.sableos.web.api.dto.ToolAuditSliceView;
import com.sableos.web.api.dto.ToolInvocationAuditView;
import com.sableos.web.api.dto.TraceAuditView;
import com.sableos.web.common.ApiResponse;
import com.sableos.web.error.ResourceNotFoundException;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 审计查询端点（P1）：按会话与按 traceId 分页读取模型 / 工具审计。
 *
 * <p>{@code llm_calls} 与 {@code tool_invocations} 早已按 {@code session_id} 落库，此前对外只有按 {@code runId}
 * 的查询。本控制器补上 「按会话」和「按 {@code traceId}」两个只读维度，带 Token 统计，与 018 的运行审计共用同一套五字段信封。
 *
 * <p><b>授权复用 018</b>：按会话查询走 {@code requireAuthenticated} → 会话存在性 → {@code
 * requireSessionAccess(READ)}（未认证 401、越权 403、不存在 404）；按 {@code traceId} 查询先 {@code
 * requireAuthenticated}，再把结果 按主体可见性过滤——无法判定归属（会话不存在）或不可见的记录一律不返回，本类不新写鉴权。
 *
 * <p><b>分页</b>：两个列表各自独立游标，固定 {@code id DESC}；{@code llmLimit} / {@code toolLimit} 取值 {@code
 * 1..200}， 缺省 50；{@code llmBefore} / {@code toolBefore} 取上一页返回的 {@code nextCursor}。分页在 SQL
 * 侧完成（仓库方法带 {@code Pageable}），不会先取全量再内存截断。
 *
 * <p>{@code nextCursor} 是本页最后一条返回记录的 {@code id}；按可见性过滤后仍沿用它，所以即便某一页的记录全被过滤掉，下一页也会继续往后 翻，不会原地重复。
 */
@RestController
@Tag(name = "Audit Query", description = "按会话 / traceId 分页查询模型与工具审计，并汇总 Token 用量（P1）")
@SuppressFBWarnings(
    value = {"SPRING_ENDPOINT", "EI_EXPOSE_REP2"},
    justification =
        "两个端点均在方法内调用 018 AccessAuthorizer：未认证 401、越权 403、会话不存在 404；"
            + "注入的 SessionManager / AccessAuthorizer / 审计读取器是协作者，本类不把它们返回给调用方。")
public class AuditQueryApiController {

  private static final Logger LOG = LoggerFactory.getLogger(AuditQueryApiController.class);

  private final SessionManager sessionManager;
  private final AccessAuthorizer authorizer;
  private final SessionAuditReader auditReader;

  public AuditQueryApiController(
      SessionManager sessionManager, AccessAuthorizer authorizer, SessionAuditReader auditReader) {
    this.sessionManager = sessionManager;
    this.authorizer = authorizer;
    this.auditReader = auditReader;
  }

  /**
   * 按会话读取一页模型审计与工具审计。
   *
   * @param sessionId 会话标识
   * @param llmLimit 模型审计单页条数（1..200，缺省 50）
   * @param llmBefore 模型审计游标：只返回 {@code id} 严格小于它的记录
   * @param toolLimit 工具审计单页条数（1..200，缺省 50）
   * @param toolBefore 工具审计游标
   * @return 两个分页切片与本页模型审计的用量汇总
   */
  @Operation(summary = "按会话分页查询审计", description = "返回该会话的模型审计与工具审计，附本页 Token 用量汇总")
  @GetMapping("/api/v1/sessions/{sessionId}/audit")
  public ApiResponse<SessionAuditView> bySession(
      @Parameter(description = "会话标识") @PathVariable String sessionId,
      @Parameter(description = "模型审计单页条数，1..200，缺省 50")
          @RequestParam(name = "llmLimit", required = false, defaultValue = "50")
          int llmLimit,
      @Parameter(description = "模型审计游标（上一页的 nextCursor）")
          @RequestParam(name = "llmBefore", required = false)
          Long llmBefore,
      @Parameter(description = "工具审计单页条数，1..200，缺省 50")
          @RequestParam(name = "toolLimit", required = false, defaultValue = "50")
          int toolLimit,
      @Parameter(description = "工具审计游标（上一页的 nextCursor）")
          @RequestParam(name = "toolBefore", required = false)
          Long toolBefore) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    Session session =
        sessionManager
            .get(sessionId)
            .orElseThrow(() -> new ResourceNotFoundException("会话不存在: " + sessionId));
    authorizer.requireSessionAccess(principal, session, SessionAction.READ);

    AuditQuery llmQuery =
        new AuditQuery(requireLimit(llmLimit, "llmLimit"), requireCursor(llmBefore, "llmBefore"));
    AuditQuery toolQuery =
        new AuditQuery(
            requireLimit(toolLimit, "toolLimit"), requireCursor(toolBefore, "toolBefore"));
    AuditPage page = auditReader.readBySessionId(sessionId, llmQuery, toolQuery);

    LOG.info(
        "Audit by session: sessionId={} llm={} tools={} status=200",
        safe(sessionId),
        page.llmCalls().items().size(),
        page.toolInvocations().items().size());
    return ApiResponse.ok(
        new SessionAuditView(
            sessionId,
            toLlmSlice(page.llmCalls()),
            toToolSlice(page.toolInvocations()),
            toUsage(page.usage())));
  }

  /**
   * 按 traceId 读取一页模型审计与工具审计。
   *
   * <p>结果按主体可见性过滤：记录所属会话不存在（无法判定归属）或当前主体不可见时不会返回，用量汇总只覆盖过滤后仍返回的记录。
   *
   * @param traceId 链路标识
   * @param llmLimit 模型审计单页条数（1..200，缺省 50）
   * @param llmBefore 模型审计游标
   * @param toolLimit 工具审计单页条数（1..200，缺省 50）
   * @param toolBefore 工具审计游标
   * @return 过滤后的两个分页切片与用量汇总
   */
  @Operation(summary = "按 traceId 分页查询审计", description = "结果按主体会话可见性过滤，附 Token 用量汇总")
  @GetMapping("/api/v1/audit/traces/{traceId}")
  public ApiResponse<TraceAuditView> byTrace(
      @Parameter(description = "链路标识（32 位小写 hex）") @PathVariable String traceId,
      @Parameter(description = "模型审计单页条数，1..200，缺省 50")
          @RequestParam(name = "llmLimit", required = false, defaultValue = "50")
          int llmLimit,
      @Parameter(description = "模型审计游标（上一页的 nextCursor）")
          @RequestParam(name = "llmBefore", required = false)
          Long llmBefore,
      @Parameter(description = "工具审计单页条数，1..200，缺省 50")
          @RequestParam(name = "toolLimit", required = false, defaultValue = "50")
          int toolLimit,
      @Parameter(description = "工具审计游标（上一页的 nextCursor）")
          @RequestParam(name = "toolBefore", required = false)
          Long toolBefore) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());

    AuditQuery llmQuery =
        new AuditQuery(requireLimit(llmLimit, "llmLimit"), requireCursor(llmBefore, "llmBefore"));
    AuditQuery toolQuery =
        new AuditQuery(
            requireLimit(toolLimit, "toolLimit"), requireCursor(toolBefore, "toolBefore"));
    AuditPage page = auditReader.readByTraceId(traceId, llmQuery, toolQuery);

    Map<String, Boolean> visibility = new HashMap<>(16);
    AuditSlice<RunAuditReader.LlmCallAuditRecord> visibleLlm =
        new AuditSlice<>(
            page.llmCalls().items().stream()
                .filter(record -> visible(principal, record.sessionId(), visibility))
                .toList(),
            page.llmCalls().hasMore(),
            page.llmCalls().nextCursor());
    AuditSlice<RunAuditReader.ToolInvocationAuditRecord> visibleTools =
        new AuditSlice<>(
            page.toolInvocations().items().stream()
                .filter(record -> visible(principal, record.sessionId(), visibility))
                .toList(),
            page.toolInvocations().hasMore(),
            page.toolInvocations().nextCursor());
    AuditUsage usage = AuditUsage.aggregate(visibleLlm.items());

    LOG.info(
        "Audit by trace: traceId={} llm={} tools={} status=200",
        safe(traceId),
        visibleLlm.items().size(),
        visibleTools.items().size());
    return ApiResponse.ok(
        new TraceAuditView(
            traceId, toLlmSlice(visibleLlm), toToolSlice(visibleTools), toUsage(usage)));
  }

  /** 主体可见性：无法判定归属（会话不存在、试跑会话）或不可见的会话一律判 false。 */
  private boolean visible(Principal principal, String sessionId, Map<String, Boolean> cache) {
    if (sessionId == null || sessionId.isBlank()) {
      return false;
    }
    Boolean cached = cache.get(sessionId);
    if (cached != null) {
      return cached;
    }
    boolean allowed =
        sessionManager
            .get(sessionId)
            .map(session -> authorizer.canViewSession(principal, session))
            .orElse(false);
    cache.put(sessionId, allowed);
    return allowed;
  }

  private static int requireLimit(int value, String field) {
    if (value < 1 || value > SessionAuditReader.MAX_LIMIT) {
      throw new IllegalArgumentException(field + " 必须在 1.." + SessionAuditReader.MAX_LIMIT + " 之间");
    }
    return value;
  }

  private static Long requireCursor(Long value, String field) {
    if (value != null && value < 1L) {
      throw new IllegalArgumentException(field + " 必须为正整数");
    }
    return value;
  }

  private static LlmCallAuditSliceView toLlmSlice(
      AuditSlice<RunAuditReader.LlmCallAuditRecord> slice) {
    return new LlmCallAuditSliceView(
        slice.items().stream().map(AuditQueryApiController::toLlm).toList(),
        slice.hasMore(),
        slice.nextCursor());
  }

  private static ToolAuditSliceView toToolSlice(
      AuditSlice<RunAuditReader.ToolInvocationAuditRecord> slice) {
    return new ToolAuditSliceView(
        slice.items().stream().map(AuditQueryApiController::toTool).toList(),
        slice.hasMore(),
        slice.nextCursor());
  }

  private static AuditUsageView toUsage(AuditUsage usage) {
    return new AuditUsageView(
        usage.promptTokens(),
        usage.completionTokens(),
        usage.totalTokens(),
        usage.cacheReadTokens(),
        usage.cacheWriteTokens(),
        usage.llmCallCount());
  }

  private static LlmCallAuditView toLlm(RunAuditReader.LlmCallAuditRecord call) {
    return new LlmCallAuditView(
        call.id(),
        call.runId(),
        call.runAssociationAvailable(),
        call.attemptIndex(),
        call.provider(),
        call.model(),
        call.usage() == null ? null : call.usage().promptTokens(),
        call.usage() == null ? null : call.usage().completionTokens(),
        call.usage() == null ? null : call.usage().totalTokens(),
        call.success(),
        call.errorMessage(),
        call.durationMs(),
        text(call.createdAt()));
  }

  private static ToolInvocationAuditView toTool(RunAuditReader.ToolInvocationAuditRecord call) {
    return new ToolInvocationAuditView(
        call.id(),
        call.runId(),
        call.runAssociationAvailable(),
        call.toolCallId(),
        call.executionMode(),
        call.toolName(),
        call.success(),
        call.errorMessage(),
        call.durationMs(),
        text(call.createdAt()),
        // 048：只暴露最小化摘要，原始入参从不出现在响应里。
        call.inputMinimized(),
        call.inputSummary());
  }

  private static String text(Instant instant) {
    return instant == null ? null : instant.toString();
  }

  /** CRLF 净化（保持 replaceAll 字面形态，findsecbugs 只认这种写法）。 */
  private static String safe(String value) {
    return (value == null) ? "" : value.replaceAll("[\r\n]", "_");
  }
}
