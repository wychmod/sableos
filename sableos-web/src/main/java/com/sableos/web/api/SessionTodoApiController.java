package com.sableos.web.api;

import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalContext;
import com.sableos.core.security.SessionAction;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.core.task.SessionTodoItem;
import com.sableos.core.task.SessionTodoStore;
import com.sableos.web.api.dto.SessionTodoView;
import com.sableos.web.common.ApiResponse;
import com.sableos.web.error.ResourceNotFoundException;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 会话任务清单门面（024）。
 *
 * <p>只读：清单的唯一写入入口仍是 {@code todo_write} 工具。归档会话（017）保留其清单，本端点按现行会话访问边界放行有权者回看。
 */
@RestController
@RequestMapping("/api/v1/sessions")
@Tag(name = "Session Todos", description = "会话任务清单（024）")
@SuppressFBWarnings(
    value = "SPRING_ENDPOINT",
    justification =
        "核心阶段 Web 层无认证是既定前提（技术方案 §7.5）；本端点自身先过 018 "
            + "AccessAuthorizer（401 / 403），暴露面另由部署方式兜底（回环绑定或认证反向代理）。")
public class SessionTodoApiController {

  private final SessionManager sessionManager;
  private final SessionTodoStore sessionTodoStore;
  private final AccessAuthorizer accessAuthorizer;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：三个协作者都是构造器注入的共享单例，本类只调用其查询与授权方法，"
              + "无返回它们的 getter，也不暴露其内部集合。撤销条件：新增暴露任一字段的 getter。")
  public SessionTodoApiController(
      SessionManager sessionManager,
      SessionTodoStore sessionTodoStore,
      AccessAuthorizer accessAuthorizer) {
    this.sessionManager = sessionManager;
    this.sessionTodoStore = sessionTodoStore;
    this.accessAuthorizer = accessAuthorizer;
  }

  /** 读取会话当前任务清单（归档会话仍可按权回看）。 */
  @GetMapping("/{sessionId}/todos")
  @Operation(summary = "读取会话任务清单")
  public ResponseEntity<ApiResponse<SessionTodoView>> getSessionTodos(
      @PathVariable String sessionId) {
    Principal principal = accessAuthorizer.requireAuthenticated(PrincipalContext.currentOrNull());
    Session session =
        sessionManager.get(sessionId).orElseThrow(() -> new ResourceNotFoundException("会话不存在"));
    accessAuthorizer.requireSessionAccess(principal, session, SessionAction.READ);
    List<SessionTodoItem> items = sessionTodoStore.get(sessionId);
    List<SessionTodoView.TodoItemView> views = new ArrayList<>(items.size());
    for (SessionTodoItem item : items) {
      views.add(new SessionTodoView.TodoItemView(item.content(), item.status(), item.activeForm()));
    }
    return ResponseEntity.ok(ApiResponse.ok(new SessionTodoView(sessionId, List.copyOf(views))));
  }
}
