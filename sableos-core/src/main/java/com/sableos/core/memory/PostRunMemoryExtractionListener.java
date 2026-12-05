package com.sableos.core.memory;

/**
 * 供 {@code AgentService} 在主运行终态落库后触发的单向钩子（027）。
 *
 * <p>实现必须自隔离一切异常：提取提交失败、执行器饱和、提取模型超时或抛错，都绝不能改写主运行的返回值、终态、事件流或会话历史。
 */
@FunctionalInterface
public interface PostRunMemoryExtractionListener {

  /** 主运行已终结且会话已落库。 */
  void onRunTerminated(MemoryExtractor.ExtractionRequest request);
}
