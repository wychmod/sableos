package com.sableos.core.run;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** 按 runId 分发事件。发布只做非阻塞 offer，慢订阅者被摘除。 */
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
    subscribers.computeIfAbsent(runId, id -> new CopyOnWriteArrayList<>()).add(subscriber);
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
        list.remove(subscriber);
        subscriber.closeOnOverflow();
      }
    }
  }

  public void closeRun(String runId) {
    CopyOnWriteArrayList<RunEventSubscriber> list = subscribers.remove(runId);
    if (list == null) {
      return;
    }
    for (RunEventSubscriber subscriber : list) {
      subscriber.close();
    }
  }

  private void detach(String runId, RunEventSubscriber subscriber) {
    CopyOnWriteArrayList<RunEventSubscriber> list = subscribers.get(runId);
    if (list == null) {
      return;
    }
    list.remove(subscriber);
  }
}
