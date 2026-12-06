package com.sableos.core.preflight;

/**
 * 一次试跑测试投递的当前结论。
 *
 * @param status 投递状态
 * @param toolCallId 取得投递资格的工具调用标识
 * @param targetAlias 配置别名（只显示别名，不显示真实地址）
 * @param reason 受控错误码或安全摘要
 */
public record TestDeliveryResult(
    TestDeliveryStatus status, String toolCallId, String targetAlias, String reason) {

  public TestDeliveryResult {
    status = (status == null) ? TestDeliveryStatus.NOT_REQUESTED : status;
  }

  /** 从未请求投递。 */
  public static TestDeliveryResult notRequested() {
    return new TestDeliveryResult(TestDeliveryStatus.NOT_REQUESTED, null, null, null);
  }
}
