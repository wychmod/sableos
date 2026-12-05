package com.sableos.tool.builtin;

import com.sableos.core.task.SessionTodoItem;
import com.sableos.core.task.SessionTodoStore;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.List;

/**
 * 把 024 之前的 {@link TodoStore} 适配成 {@link SessionTodoStore}（024）。
 *
 * <p>存在的唯一目的是让既有 {@code TodoToolsTest} 与任何仍持有 {@code TodoStore} 的调用方零改动继续工作； 生产装配直接注入 {@code
 * JpaSessionTodoStore}，不经过本适配器。
 */
final class TodoStoreSessionAdapter implements SessionTodoStore {

  private final TodoStore delegate;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：TodoStore 是注入的协作者引用，本类不暴露它、也不返回其内部集合。" + "撤销条件：新增暴露该字段的 getter。")
  TodoStoreSessionAdapter(TodoStore delegate) {
    this.delegate = delegate;
  }

  @Override
  public void replace(String sessionId, List<SessionTodoItem> todos) {
    List<TodoItem> items = new ArrayList<>(todos.size());
    for (SessionTodoItem item : todos) {
      items.add(new TodoItem(item.content(), item.status(), item.activeForm()));
    }
    delegate.replace(sessionId, items);
  }

  @Override
  public List<SessionTodoItem> get(String sessionId) {
    List<TodoItem> stored = delegate.get(sessionId);
    List<SessionTodoItem> items = new ArrayList<>(stored.size());
    for (TodoItem item : stored) {
      items.add(new SessionTodoItem(item.content(), item.status(), item.activeForm()));
    }
    return List.copyOf(items);
  }
}
