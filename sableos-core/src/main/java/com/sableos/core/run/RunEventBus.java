package com.sableos.core.run;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 按 runId 分发事件。发布只做非阻塞 offer，慢订阅者被摘除。
 *
 * <p><b>空列表必须删除</b>：订阅者断开（SSE 完成、断线、溢出）后如果只把元素移出列表、保留空列表，按 runId 建的 map 会随运行次数
 * 无限增长——单实例长跑迟早变成内存泄露。所以 subscribe / detach / 溢出三条路径都经 {@link ConcurrentMap#compute} 处理， 列表空了就整体移除。
 */
public final class RunEventBus {

  private final int queueCapacity;
  private final ConcurrentMap<String, CopyOnWriteArrayList<RunEventSubscriber>> subscribers =
      new ConcurrentHashMap<>();

  public RunEventBus(int defaultQueueCapacity) {
    if (defaultQueueCapacity <= 0) {
      throw new IllegalArgumentException("订阅队列容量必须大于 0");
    }
    this.queueCapacity = defaultQueueCapacity;
  }

  public int queueCapacity() {
    return queueCapacity;
  }

  public AutoCloseable subscribe(String runId, RunEventSubscriber subscriber) {
    // compute 而非 computeIfAbsent + add：与 detach 的「空列表即移除」在同一原子操作里决出胜负，
    // 避免「刚拿到列表就被并发 detach 移除」导致订阅者永久收不到事件。
    subscribers.compute(
        runId,
        (id, existing) -> {
          CopyOnWriteArrayList<RunEventSubscriber> list =
              existing == null ? new CopyOnWriteArrayList<>() : existing;
          list.add(subscriber);
          return list;
        });
    return () -> detach(runId, subscriber);
  }

  public void publish(RunEvent event) {
    if (event == null) {
      return;
    }
    CopyOnWriteArrayList<RunEventSubscriber> list = subscribers.get(event.runId());
    if (list == null) {
      return;
    }
    for (RunEventSubscriber subscriber : List.copyOf(list)) {
      if (!subscriber.offer(event)) {
        removeSubscriber(event.runId(), subscriber);
        subscriber.closeOnOverflow();
      }
    }
  }

  private void detach(String runId, RunEventSubscriber subscriber) {
    removeSubscriber(runId, subscriber);
  }

  private void removeSubscriber(String runId, RunEventSubscriber subscriber) {
    subscribers.computeIfPresent(
        runId,
        (id, list) -> {
          list.remove(subscriber);
          return list.isEmpty() ? null : list;
        });
  }
}
