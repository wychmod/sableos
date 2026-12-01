package com.sableos.tool.builtin;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 进程内的任务清单。每个 {@code sessionId} 一个桶，桶与桶互不影响。
 *
 * <p>不落库、不写日志。进程退出后清单消失。不用 {@code synchronized}：虚拟线程在 JDK 21 会被钉住，这里只做 map 替换。
 */
public final class InMemoryTodoStore implements TodoStore {

  private final Map<String, List<TodoItem>> buckets = new ConcurrentHashMap<>();

  @Override
  public void replace(String sessionId, List<TodoItem> todos) {
    buckets.put(
        Objects.requireNonNull(sessionId, "sessionId 不能为空"),
        List.copyOf(Objects.requireNonNull(todos, "todos 不能为空")));
  }

  @Override
  public List<TodoItem> get(String sessionId) {
    List<TodoItem> stored = buckets.get(Objects.requireNonNull(sessionId, "sessionId 不能为空"));
    if (stored == null) {
      return List.of();
    }
    return List.copyOf(stored);
  }
}
