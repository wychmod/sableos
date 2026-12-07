package com.sableos.core.prompt;

import java.util.Optional;

/**
 * 超阈值工具结果的外置缓存发布口（019 → 034 生产端接线）。
 *
 * <p>019 只负责「把哪条结果外置」，物理落盘、受管根核实与登记由实现类完成。未装配实现时退回内联缓存，行为与 019 Phase 1 一致。
 */
public interface ToolResultCachePublisher {

  /**
   * 发布一条工具结果派生缓存并登记为 {@code TOOL_RESULT_CACHE} 产物。
   *
   * @param request 待发布的正文与来源
   * @return 已登记的产物 ID；无法发布（未装配、沙箱拒绝、登记冲突）时返回空，由调用方退回内联缓存
   */
  Optional<String> publish(PublishRequest request);

  /** 未装配时的空实现：一律退回内联缓存。 */
  ToolResultCachePublisher NONE = request -> Optional.empty();

  /**
   * 发布请求。
   *
   * @param refId 019 引用标识（同时用作存储键的可读片段）
   * @param sessionId 会话标识
   * @param runId 来源运行（为 null 时不外置：产物必须可追溯到来源运行）
   * @param content 原始工具返回正文
   */
  record PublishRequest(String refId, String sessionId, String runId, String content) {}
}
