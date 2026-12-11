package com.sableos.core.tool;

/**
 * 工具增量输出的发布口（045）。core 定义端口、tool 消费，core 侧适配到 018 {@code RunEventSink}—— 依赖方向与 021 / 025
 * 的既有做法一致，不新增模块边。
 *
 * <p><b>脱敏不在这里做</b>：实现方（{@code RunEventToolOutputPublisher}）在发布前统一用 {@code SensitiveDataSanitizer}
 * 处理，规则只有一份；工具侧只负责按行 / 块切分，保证跨块的凭据落在同一段里。
 *
 * <p>实现必须非阻塞、不可抛：发布是旁路，任何异常都不得让工具调用失败。
 */
public interface ToolOutputPublisher {

  /**
   * 发布一段增量。
   *
   * @param stream 通道
   * @param seq 该通道内的序号，从 1 单调递增
   * @param text 已切分好的文本（未脱敏，由实现方负责）
   * @param truncated 是否为「后续输出不再发布」的提示段
   */
  void publish(ToolOutputStream stream, long seq, String text, boolean truncated);
}
