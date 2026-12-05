package com.sableos.tool.builtin;

import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileContext;
import com.sableos.core.task.SessionTodoItem;
import com.sableos.core.task.SessionTodoStore;
import com.sableos.core.tool.SideEffectClass;
import com.sableos.core.tool.ToolAttributes;
import com.sableos.core.trace.TraceContext;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.List;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * 当前会话的任务清单（{@code todo_write}）。
 *
 * <p>每次调用传入完整列表，服务端整表覆盖，不做增量合并。清单只出现在本次工具结果里，不注入 system prompt。拿不到当前会话或当前 Profile 时直接失败，不写到某个全局桶。
 *
 * <p>024 起存储上提为 {@link SessionTodoStore}（生产实现落 {@code session_todos} 表，跨重启可恢复）； {@code @Tool}
 * 名、参数、校验与渲染格式 100% 不变，{@link TodoStore} 构造保留以兼容既有调用方与测试。
 *
 * <p>本工具只读写当前会话的清单存储，不碰文件、进程或网络，因此没有 {@code Sandbox} 目标。审计仍由 {@code ToolExecutor} 落 {@code
 * tool_invocations}，这里不写日志。
 */
public class TodoTools {

  private final SessionTodoStore store;

  /**
   * 024 之前既有构造：把 {@link TodoStore} 适配成 {@link SessionTodoStore}。
   *
   * @param store 按会话分桶的清单存储；本类只持有协作者引用，没有返回它的 getter
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：TodoStore 是注入的协作者引用，本类不暴露它、也不返回其内部集合；"
              + "共享同一份存储正是按 sessionId 分桶的设计。撤销条件：新增暴露该字段的 getter。")
  public TodoTools(TodoStore store) {
    this.store = new TodoStoreSessionAdapter(store);
  }

  /**
   * 024：直接注入持久化清单存储。
   *
   * @param store 按会话隔离的清单持久化端口
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：SessionTodoStore 是注入的协作者引用，本类不暴露它、也不返回其内部集合。" + "撤销条件：新增暴露该字段的 getter。")
  public TodoTools(SessionTodoStore store) {
    this.store = store;
  }

  @Tool(name = "todo_write", description = "创建或更新当前会话的任务清单（每次传全量列表）")
  @ToolAttributes(sideEffectClass = SideEffectClass.WRITE)
  public String todoWrite(@ToolParam(description = "任务列表，整体替换旧清单") List<TodoItem> todos) {
    String sessionId = currentSessionId();
    validate(todos);
    store.replace(sessionId, toSessionItems(todos));
    return render(todos);
  }

  private static List<SessionTodoItem> toSessionItems(List<TodoItem> todos) {
    List<SessionTodoItem> items = new ArrayList<>(todos.size());
    for (TodoItem item : todos) {
      items.add(new SessionTodoItem(item.content(), item.status(), item.activeForm()));
    }
    return List.copyOf(items);
  }

  /**
   * 会话标识取自 {@link TraceContext}（{@code AgentService} 在跑循环前写入），Profile 取自 {@link ProfileContext}。
   * 缺一不可：缺了就点名是哪一个，并且到此返回，不调用存储。
   */
  private static String currentSessionId() {
    Profile profile = ProfileContext.current();
    String sessionId = TraceContext.business(TraceContext.MDC_SESSION_ID);
    boolean missingProfile = profile == null;
    boolean missingSession = !hasText(sessionId);
    if (missingProfile && missingSession) {
      throw new IllegalStateException("拿不到当前会话与 Profile，拒绝写入任务清单");
    }
    if (missingProfile) {
      throw new IllegalStateException("拿不到当前 Profile，拒绝写入任务清单");
    }
    if (missingSession) {
      throw new IllegalStateException("拿不到当前会话，拒绝写入任务清单");
    }
    return sessionId;
  }

  /** 校验不过就抛，调用方不得落库。两个及以上 {@code in_progress} 时，消息里点名每一项。 */
  private static void validate(List<TodoItem> todos) {
    if (todos == null) {
      throw new IllegalArgumentException("任务列表不能为 null；清空清单请传空列表");
    }
    List<String> inProgress = new ArrayList<>();
    for (int i = 0; i < todos.size(); i++) {
      TodoItem item = todos.get(i);
      int index = i + 1;
      if (item == null) {
        throw new IllegalArgumentException("第 " + index + " 个任务为空");
      }
      if (!hasText(item.content())) {
        throw new IllegalArgumentException("第 " + index + " 个任务的 content 不能为空");
      }
      if (!TodoItem.isAllowedStatus(item.status())) {
        throw new IllegalArgumentException(
            "第 "
                + index
                + " 个任务的 status 非法："
                + item.status()
                + "（只允许 pending、in_progress、completed）");
      }
      if (TodoItem.IN_PROGRESS.equals(item.status())) {
        inProgress.add("第 " + index + " 项「" + item.content() + "」");
      }
    }
    if (inProgress.size() > 1) {
      throw new IllegalArgumentException(
          "任务清单最多只能有一个 in_progress，当前有 "
              + inProgress.size()
              + " 个："
              + String.join("、", inProgress));
    }
  }

  /**
   * 把清单渲染成模型下一轮能直接读的文本。符号与规格一致：{@code [ ] 待办}、{@code [~] 进行中}、{@code [x] 已完成}，末行是 {@code 已完成
   * done/total}。进行中且给了 {@code activeForm} 时，把展示文案附在描述后面。
   */
  static String render(List<TodoItem> todos) {
    int completed = 0;
    List<String> lines = new ArrayList<>(todos.size() + 1);
    for (TodoItem item : todos) {
      if (TodoItem.COMPLETED.equals(item.status())) {
        completed++;
      }
      lines.add(renderLine(item));
    }
    lines.add("已完成 " + completed + "/" + todos.size());
    return String.join("\n", lines);
  }

  private static String renderLine(TodoItem item) {
    String prefix =
        switch (item.status()) {
          case TodoItem.PENDING -> "[ ] 待办 ";
          case TodoItem.IN_PROGRESS -> "[~] 进行中 ";
          case TodoItem.COMPLETED -> "[x] 已完成 ";
          default -> throw new IllegalArgumentException("status 非法：" + item.status());
        };
    String text = item.content();
    if (TodoItem.IN_PROGRESS.equals(item.status()) && hasText(item.activeForm())) {
      text = text + "（" + item.activeForm() + "）";
    }
    return prefix + text;
  }

  private static boolean hasText(String value) {
    return value != null && !value.isBlank();
  }
}
