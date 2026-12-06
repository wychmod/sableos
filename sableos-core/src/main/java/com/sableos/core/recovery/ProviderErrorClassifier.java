package com.sableos.core.recovery;

import com.sableos.core.provider.ProviderResponse;
import java.util.List;
import java.util.Map;

/**
 * 跨协议确定性故障与截断分类器（依赖倒置：core 定义接口，provider 模块实现）。
 *
 * <p>任何无法归入明确可恢复规则的异常或响应，一律返回 {@link FailureCategory#UNRECOVERABLE}。
 */
public interface ProviderErrorClassifier {

  /**
   * 分类上游异常（HTTP 响应异常、SDK 异常、传输异常、Mock 注入异常）。
   *
   * @param providerName provider 名
   * @param providerType 协议类型；实现可忽略并用自身配置解析
   * @param error 原始异常
   * @return 确定性的分类结果，永不为 null
   */
  ClassifiedProviderFailure classifyFailure(
      String providerName, String providerType, Throwable error);

  /**
   * 分类已返回的模型响应是否属于输出截断或含残缺工具调用。
   *
   * <p>正常完成（STOP / 完整合法 TOOL_CALLS）返回 {@code null}。
   *
   * @param observedToolCallDeltaInStream 流式聚合期间是否收到过任何 tool_calls 分片
   */
  ClassifiedProviderFailure classifyResponse(
      String providerName,
      String providerType,
      ProviderResponse response,
      boolean observedToolCallDeltaInStream);

  /**
   * 分类流式 HTTP 状态错误（响应体与响应头在流式路径上不会生成 RestClient 异常）。
   *
   * <p>默认实现把状态码当作不可确认的上游错误；协议实现应覆盖为精确映射。
   */
  default ClassifiedProviderFailure classifyHttp(
      String providerName,
      String providerType,
      int statusCode,
      Map<String, List<String>> headers,
      String responseBody) {
    return new ClassifiedProviderFailure(
        FailureCategory.UNRECOVERABLE,
        statusCode,
        null,
        null,
        false,
        null,
        false,
        RecoveryReasonCode.UPSTREAM_SERVER_OR_AMBIGUOUS_ERROR,
        "HTTP " + statusCode);
  }
}
