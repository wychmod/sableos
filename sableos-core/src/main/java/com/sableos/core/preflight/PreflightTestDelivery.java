package com.sableos.core.preflight;

import java.time.Instant;

/**
 * 受控测试投递端口：core 只定义边界，真实发送由 {@code sableos-tool} 的 notify 实现。
 *
 * <p>实现必须先用 {@link PreflightStore#claimTestDelivery} 取得每个 {@code runId} 的唯一发送资格；未发送的选择走 {@link
 * PreflightStore#recordTestDeliveryWithoutSend}，实际开始的发送在结束后走 {@link
 * PreflightStore#settleTestDelivery}。发送地址只能由部署映射解析，试跑输入与模型参数均无法指定。
 */
public interface PreflightTestDelivery {

  /**
   * 尝试一次受控测试投递。
   *
   * @param request 投递请求（目标由部署映射解析）
   * @return 本次投递结论；{@code IN_PROGRESS} 不允许出现在返回值中
   */
  TestDeliveryOutcome deliver(DeliveryRequest request);

  /** 一次测试投递请求。 */
  record DeliveryRequest(
      String runId,
      String sessionId,
      String toolCallId,
      String profileName,
      String channel,
      String content,
      Instant deadline) {}

  /** 投递结论。 */
  record TestDeliveryOutcome(TestDeliveryStatus status, String targetAlias, String reason) {

    public TestDeliveryOutcome {
      status = (status == null) ? TestDeliveryStatus.FAILED : status;
    }
  }
}
