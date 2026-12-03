package com.sableos.core.run;

/** 一个订阅者。入队必须非阻塞。 */
public interface RunEventSubscriber extends AutoCloseable {

  /** 返回 false 表示队列已满，总线会摘掉这个订阅者。 */
  boolean offer(RunEvent event);

  /** 慢消费者溢出时关闭，不影响其他订阅者。 */
  void closeOnOverflow();

  @Override
  void close();
}
