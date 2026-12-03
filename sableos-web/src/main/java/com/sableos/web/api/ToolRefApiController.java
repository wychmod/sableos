package com.sableos.web.api;

import com.sableos.core.prompt.ToolResultRef;
import com.sableos.core.prompt.ToolResultRefContent;
import com.sableos.core.prompt.ToolResultRefStore;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalContext;
import com.sableos.core.security.SessionAction;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.web.api.dto.ToolResultRefDetailView;
import com.sableos.web.api.dto.ToolResultRefSummaryView;
import com.sableos.web.common.ApiResponse;
import com.sableos.web.error.ResourceNotFoundException;
import com.sableos.web.security.SecurityProperties;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Instant;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 超预算工具结果的受权回查端点（019，契约见 {@code specs/019-context-budget/contracts/tool-ref-api.md} §1）。
 *
 * <p>鉴权顺序固定：未认证 → 401（不查业务表）；会话不存在 → 404；无权访问该会话 → 403； 授权通过后才以 {@code (sessionId, refId)}
 * 联合查询，跨会话（即便存在）返回 404，绝不泄露引用存在性。响应统一 5 字段信封。
 */
@RestController
@RequestMapping("/api/v1/sessions/{sessionId}/tool-refs")
@SuppressFBWarnings(
    value = {"SPRING_ENDPOINT", "EI_EXPOSE_REP2"},
    justification =
        "SPRING_ENDPOINT：这些端点在方法内调用 AccessAuthorizer 做对象级鉴权，未认证 401、无权 403、跨会话 404。"
            + "EI_EXPOSE_REP2：SessionManager / ToolResultRefStore / AccessAuthorizer 均为注入的 Spring 协作者，"
            + "本类不返回它们；端点内逐次调用 AccessAuthorizer 做对象级鉴权。")
public class ToolRefApiController {

  /** 列表最多返回的引用条数（契约 §1.2）。 */
  static final int MAX_LIST = 100;

  /** 单次回查最大字符数上限（契约 §1.1）。 */
  static final int MAX_CHARS_LIMIT = 100_000;

  private final SessionManager sessionManager;
  private final ToolResultRefStore refStore;
  private final AccessAuthorizer authorizer;

  @org.springframework.beans.factory.annotation.Autowired
  public ToolRefApiController(
      SessionManager sessionManager,
      ToolResultRefStore refStore,
      AccessAuthorizer authorizer,
      SecurityProperties securityProperties) {
    this(sessionManager, refStore, authorizer);
  }

  ToolRefApiController(
      SessionManager sessionManager, ToolResultRefStore refStore, AccessAuthorizer authorizer) {
    this.sessionManager = sessionManager;
    this.refStore = refStore;
    this.authorizer = authorizer;
  }

  /** 列出当前授权会话下的引用元数据（不含全文，按创建时间倒序，最多 100 条）。 */
  @GetMapping
  public ApiResponse<List<ToolResultRefSummaryView>> list(@PathVariable String sessionId) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    Session session = requireSession(sessionId);
    authorizer.requireSessionAccess(principal, session, SessionAction.READ);
    return ApiResponse.ok(
        refStore.listBySession(sessionId).stream()
            .limit(MAX_LIST)
            .map(ToolRefApiController::toSummary)
            .toList());
  }

  /** 按原会话授权回查完整原始记录（分页）。 */
  @GetMapping("/{refId}")
  public ApiResponse<ToolResultRefDetailView> get(
      @PathVariable String sessionId,
      @PathVariable String refId,
      @RequestParam(name = "offsetChars", defaultValue = "0") int offsetChars,
      @RequestParam(name = "maxChars", defaultValue = "20000") int maxChars) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    Session session = requireSession(sessionId);
    authorizer.requireSessionAccess(principal, session, SessionAction.READ);
    if (offsetChars < 0) {
      throw new IllegalArgumentException("offsetChars 不能为负数");
    }
    if (maxChars < 1 || maxChars > MAX_CHARS_LIMIT) {
      throw new IllegalArgumentException("maxChars 必须在 1.." + MAX_CHARS_LIMIT + " 内");
    }
    ToolResultRefContent content =
        refStore
            .readContent(sessionId, refId, offsetChars, maxChars)
            .orElseThrow(() -> new ResourceNotFoundException("工具结果引用不存在: " + refId));
    return ApiResponse.ok(toDetail(content));
  }

  private Session requireSession(String sessionId) {
    return sessionManager
        .get(sessionId)
        .orElseThrow(() -> new ResourceNotFoundException("会话不存在: " + sessionId));
  }

  private static ToolResultRefSummaryView toSummary(ToolResultRef ref) {
    return new ToolResultRefSummaryView(
        ref.refId(),
        ref.toolName(),
        ref.messageIndex(),
        ref.originalChars(),
        ref.status().name(),
        ref.snippetText(),
        text(ref.createdAt()),
        text(ref.expiresAt()));
  }

  private static ToolResultRefDetailView toDetail(ToolResultRefContent content) {
    ToolResultRef ref = content.metadata();
    return new ToolResultRefDetailView(
        ref.refId(),
        ref.sessionId(),
        ref.runId(),
        ref.toolName(),
        ref.messageIndex(),
        content.effectiveStatus().name(),
        ref.originalChars(),
        ref.contentSha256(),
        content.offsetChars(),
        content.returnedChars(),
        content.totalChars(),
        content.hasMore(),
        content.content(),
        content.unavailableReason(),
        text(ref.createdAt()),
        text(ref.expiresAt()));
  }

  private static String text(Instant instant) {
    return instant == null ? null : instant.toString();
  }
}
