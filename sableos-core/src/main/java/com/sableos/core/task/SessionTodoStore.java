package com.sableos.core.task;

import java.util.List;

/**
 * 按 {@code sessionId} 隔离的会话任务清单持久化契约（024）。
 *
 * <p>生产实现为 {@code com.sableos.storage.task.JpaSessionTodoStore}（Flyway V13 {@code session_todos}）。
 * 每次写入整表替换当前会话清单，空列表清空当前会话；绝不影响其它会话，也绝不影响 {@code team_tasks}。 会话软归档（017）不得删除对应记录。
 */
public interface SessionTodoStore {

  /**
   * 用完整清单覆盖该会话记录；{@code todos} 为空列表时清除该会话记录。
   *
   * @param sessionId 会话标识，不能为空
   * @param todos 完整清单（调用方已校验），不能为 null
   */
  void replace(String sessionId, List<SessionTodoItem> todos);

  /**
   * 读取该会话最新清单（含软归档会话）；从未写入或已清空时返回不可变空列表。
   *
   * @param sessionId 会话标识，不能为空
   * @return 不可变快照
   */
  List<SessionTodoItem> get(String sessionId);
}
