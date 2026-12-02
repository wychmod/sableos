package com.sableos.tool.builtin;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * 进程内的任务清单。每个 {@code sessionId} 一个桶，桶与桶互不影响。
 *
 * <p>不落库、不写日志。进程退出后清单消失。不用 {@code synchronized}：虚拟线程在 JDK 21 会被钉住，这里只做 map 替换。
 *
 * <p>桶数有上限：显式新开会持续产生新的 sessionId，不设上限会无界增长；超过后按首次写入顺序淘汰最老的桶。
 */
public final class InMemoryTodoStore implements TodoStore {

  /** 进程内最多保留的会话桶数。 */
  static final int MAX_BUCKETS = 1024;

  private final Map<String, List<TodoItem>> buckets = new ConcurrentHashMap<>();

  private final Queue<String> writtenOrder = new ConcurrentLinkedQueue<>();

  @Override
  public void replace(String sessionId, List<TodoItem> todos) {
    String key = Objects.requireNonNull(sessionId, "sessionId 不能为空");
    List<TodoItem> snapshot = List.copyOf(Objects.requireNonNull(todos, "todos 不能为空"));
    if (buckets.put(key, snapshot) == null) {
      writtenOrder.add(key);
      evictOverflow();
    }
  }

  private void evictOverflow() {
    while (buckets.size() > MAX_BUCKETS) {
      String oldest = writtenOrder.poll();
      if (oldest == null) {
        return;
      }
      buckets.remove(oldest);
    }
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
