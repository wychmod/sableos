package com.sableos.provider;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.provider.FinishReason;
import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.recovery.ClassifiedProviderFailure;
import com.sableos.core.recovery.FailureCategory;
import com.sableos.core.recovery.RecoveryReasonCode;
import com.sableos.core.security.SensitiveDataSanitizer;
import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;

/** 032：OpenAI / DashScope / Mock 的确定性错误与截断分类矩阵。 */
class SpringAiProviderErrorClassifierTest {

  private static final Instant NOW = Instant.parse("2026-12-06T00:00:00Z");
  private final SpringAiProviderErrorClassifier classifier =
      new SpringAiProviderErrorClassifier(
          new ProvidersProperties(List.of()),
          new SensitiveDataSanitizer(List.of()),
          Clock.fixed(NOW, ZoneOffset.UTC));

  @Test
  @DisplayName("429 带 Retry-After 秒数时解析为可取消等待")
  void rateLimitWithRetryAfterSeconds() {
    ClassifiedProviderFailure failure =
        classifier.classifyHttp(
            "stub",
            "openai",
            429,
            Map.of("Retry-After", List.of("2")),
            "{\"error\":{\"code\":\"rate_limit_exceeded\",\"message\":\"slow down\"}}");

    assertThat(failure.category()).isEqualTo(FailureCategory.RATE_LIMIT);
    assertThat(failure.httpStatus()).isEqualTo(429);
    assertThat(failure.retryAfter()).isEqualTo(Duration.ofSeconds(2));
    assertThat(failure.retryAfterPresent()).isTrue();
    assertThat(failure.reasonCode()).isEqualTo(RecoveryReasonCode.RATE_LIMIT_RETRY_AFTER);
    assertThat(failure.safeToContinue()).isFalse();
  }

  @Test
  @DisplayName("429 缺等待提示时按 BOUNDED_WAIT 候选")
  void rateLimitWithoutHint() {
    ClassifiedProviderFailure failure =
        classifier.classifyHttp("stub", "openai", 429, Map.of(), "");

    assertThat(failure.category()).isEqualTo(FailureCategory.RATE_LIMIT);
    assertThat(failure.retryAfterPresent()).isFalse();
    assertThat(failure.reasonCode())
        .isEqualTo(RecoveryReasonCode.RATE_LIMIT_MISSING_HINT_BOUNDED_WAIT);
  }

  @Test
  @DisplayName("429 RFC1123 Retry-After 按注入时钟解析")
  void rateLimitWithRfc1123Hint() {
    ClassifiedProviderFailure failure =
        classifier.classifyHttp(
            "stub",
            "openai",
            429,
            Map.of("Retry-After", List.of("Sun, 6 Dec 2026 00:00:02 GMT")),
            "");

    assertThat(failure.retryAfter()).isEqualTo(Duration.ofSeconds(2));
    assertThat(failure.retryAfterPresent()).isTrue();
  }

  @Test
  @DisplayName("429 Go 风格 x-ratelimit-reset 提示按较大值解析")
  void rateLimitWithGoDurationHints() {
    ClassifiedProviderFailure failure =
        classifier.classifyHttp(
            "stub",
            "openai",
            429,
            Map.of(
                "x-ratelimit-reset-requests", List.of("500ms"),
                "x-ratelimit-reset-tokens", List.of("1m30s")),
            "");

    assertThat(failure.retryAfter()).isEqualTo(Duration.ofSeconds(90));
  }

  @Test
  @DisplayName("429 insufficient_quota 归属额耗尽，不等待")
  void quotaExhaustedOn429() {
    ClassifiedProviderFailure failure =
        classifier.classifyHttp(
            "stub",
            "openai",
            429,
            Map.of("Retry-After", List.of("1")),
            "{\"error\":{\"code\":\"insufficient_quota\",\"message\":\"billing\"}}");

    assertThat(failure.category()).isEqualTo(FailureCategory.UNRECOVERABLE);
    assertThat(failure.reasonCode()).isEqualTo(RecoveryReasonCode.QUOTA_OR_BILLING_EXHAUSTED);
    assertThat(failure.retryAfterPresent()).isFalse();
  }

  @Test
  @DisplayName("429 可重试 code 与计费 type 并存时优先归额耗尽")
  void quotaTypeOverridesRetryableCodeOn429() {
    ClassifiedProviderFailure failure =
        classifier.classifyHttp(
            "stub",
            "openai",
            429,
            Map.of("Retry-After", List.of("1")),
            "{\"error\":{\"code\":\"rate_limit_exceeded\","
                + "\"type\":\"insufficient_quota\",\"message\":\"billing\"}}");

    assertThat(failure.category()).isEqualTo(FailureCategory.UNRECOVERABLE);
    assertThat(failure.reasonCode()).isEqualTo(RecoveryReasonCode.QUOTA_OR_BILLING_EXHAUSTED);
    assertThat(failure.providerErrorCode()).isEqualTo("insufficient_quota");
    assertThat(failure.retryAfterPresent()).isFalse();
  }

  @Test
  @DisplayName("429 仅 type 为 insufficient_quota 时仍归额耗尽")
  void quotaTypeOnlyOn429() {
    ClassifiedProviderFailure failure =
        classifier.classifyHttp(
            "stub",
            "openai",
            429,
            Map.of(),
            "{\"error\":{\"type\":\"insufficient_quota\",\"message\":\"billing\"}}");

    assertThat(failure.category()).isEqualTo(FailureCategory.UNRECOVERABLE);
    assertThat(failure.reasonCode()).isEqualTo(RecoveryReasonCode.QUOTA_OR_BILLING_EXHAUSTED);
    assertThat(failure.providerErrorCode()).isEqualTo("insufficient_quota");
  }

  @Test
  @DisplayName("401 / 403 归鉴权权限错误")
  void authErrorsAreUnrecoverable() {
    assertThat(classifier.classifyHttp("stub", "openai", 401, Map.of(), "").reasonCode())
        .isEqualTo(RecoveryReasonCode.AUTH_OR_PERMISSION_ERROR);
    assertThat(classifier.classifyHttp("stub", "openai", 403, Map.of(), "").category())
        .isEqualTo(FailureCategory.UNRECOVERABLE);
  }

  @Test
  @DisplayName("400 非法 Schema 归不可恢复，context_length_exceeded 归上下文超长")
  void badRequestMapsByCode() {
    ClassifiedProviderFailure schema =
        classifier.classifyHttp(
            "stub",
            "openai",
            400,
            Map.of(),
            "{\"error\":{\"code\":\"invalid_request_error\",\"message\":\"missing field\"}}");
    ClassifiedProviderFailure context =
        classifier.classifyHttp(
            "stub",
            "openai",
            400,
            Map.of(),
            "{\"error\":{\"code\":\"context_length_exceeded\","
                + "\"message\":\"This model's maximum context length is 8192 tokens\"}}");

    assertThat(schema.category()).isEqualTo(FailureCategory.UNRECOVERABLE);
    assertThat(schema.reasonCode()).isEqualTo(RecoveryReasonCode.INVALID_REQUEST_OR_SCHEMA);
    assertThat(context.category()).isEqualTo(FailureCategory.CONTEXT_TOO_LONG);
    assertThat(context.reportedContextWindowTokens()).isEqualTo(8192);
  }

  @Test
  @DisplayName("413 归上下文超长")
  void payloadTooLargeIsContextTooLong() {
    ClassifiedProviderFailure failure =
        classifier.classifyHttp("stub", "openai", 413, Map.of(), "");

    assertThat(failure.category()).isEqualTo(FailureCategory.CONTEXT_TOO_LONG);
  }

  @Test
  @DisplayName("404 / 5xx / 未知状态码均不可恢复")
  void otherStatusesAreUnrecoverable() {
    assertThat(classifier.classifyHttp("stub", "openai", 404, Map.of(), "").reasonCode())
        .isEqualTo(RecoveryReasonCode.INVALID_REQUEST_OR_SCHEMA);
    assertThat(classifier.classifyHttp("stub", "openai", 503, Map.of(), "").reasonCode())
        .isEqualTo(RecoveryReasonCode.UPSTREAM_SERVER_OR_AMBIGUOUS_ERROR);
    assertThat(classifier.classifyHttp("stub", "openai", 418, Map.of(), "").reasonCode())
        .isEqualTo(RecoveryReasonCode.UNKNOWN_ERROR);
  }

  @Test
  @DisplayName("DashScope Throttling / Arrearage / 超长参数按协议映射")
  void dashScopeMappings() {
    ClassifiedProviderFailure throttling =
        classifier.classifyHttp(
            "dash",
            "dashscope",
            429,
            Map.of(),
            "{\"code\":\"Throttling\",\"message\":\"Requests rate limit exceeded\"}");
    ClassifiedProviderFailure arrearage =
        classifier.classifyHttp(
            "dash",
            "dashscope",
            400,
            Map.of(),
            "{\"code\":\"Arrearage\",\"message\":\"Access denied\"}");
    ClassifiedProviderFailure tooLong =
        classifier.classifyHttp(
            "dash",
            "dashscope",
            400,
            Map.of(),
            "{\"code\":\"InvalidParameter\",\"message\":\"Range of input length exceeds maximum\"}");

    assertThat(throttling.category()).isEqualTo(FailureCategory.RATE_LIMIT);
    assertThat(arrearage.reasonCode()).isEqualTo(RecoveryReasonCode.QUOTA_OR_BILLING_EXHAUSTED);
    assertThat(tooLong.category()).isEqualTo(FailureCategory.CONTEXT_TOO_LONG);
  }

  @Test
  @DisplayName("HTTP 异常与传输异常从 throwable 归因")
  void classifyFailureFindsHttpAndTransportCauses() {
    HttpHeaders headers = new HttpHeaders();
    headers.put("Retry-After", List.of("3"));
    HttpClientErrorException tooMany =
        new HttpClientErrorException(
            HttpStatus.TOO_MANY_REQUESTS,
            "Too Many Requests",
            headers,
            "{\"error\":{\"code\":\"rate_limit_exceeded\"}}"
                .getBytes(java.nio.charset.StandardCharsets.UTF_8),
            java.nio.charset.StandardCharsets.UTF_8);
    HttpServerErrorException unavailable =
        new HttpServerErrorException(HttpStatus.SERVICE_UNAVAILABLE);
    IOException transport = new IOException("connection reset");
    HttpTimeoutException timeout = new HttpTimeoutException("read timed out");

    assertThat(classifier.classifyFailure("stub", "openai", tooMany).retryAfter())
        .isEqualTo(Duration.ofSeconds(3));
    assertThat(classifier.classifyFailure("stub", "openai", unavailable).reasonCode())
        .isEqualTo(RecoveryReasonCode.UPSTREAM_SERVER_OR_AMBIGUOUS_ERROR);
    assertThat(classifier.classifyFailure("stub", "openai", transport).reasonCode())
        .isEqualTo(RecoveryReasonCode.UPSTREAM_SERVER_OR_AMBIGUOUS_ERROR);
    assertThat(classifier.classifyFailure("stub", "openai", timeout).reasonCode())
        .isEqualTo(RecoveryReasonCode.UPSTREAM_SERVER_OR_AMBIGUOUS_ERROR);
    assertThat(classifier.classifyFailure("stub", "openai", null).reasonCode())
        .isEqualTo(RecoveryReasonCode.UNKNOWN_ERROR);
  }

  @Test
  @DisplayName("错误摘要脱敏且不含密钥")
  void safeMessageRedactsSecrets() {
    ClassifiedProviderFailure failure =
        classifier.classifyHttp(
            "stub",
            "openai",
            401,
            Map.of(),
            "{\"error\":{\"message\":\"bad key sk-superSecretKey1234567890\"}}");

    assertThat(failure.safeMessage()).doesNotContain("sk-superSecretKey1234567890");
    assertThat(failure.safeMessage()).contains("[REDACTED]");
  }

  @Test
  @DisplayName("LENGTH + 纯文本无工具调用可安全续写")
  void responseLengthWithTextIsSafelyContinuable() {
    ClassifiedProviderFailure failure =
        classifier.classifyResponse(
            "stub",
            "openai",
            new ProviderResponse("正文被截断", List.of(), null, FinishReason.LENGTH),
            false);

    assertThat(failure.category()).isEqualTo(FailureCategory.OUTPUT_TRUNCATED);
    assertThat(failure.reasonCode()).isEqualTo(RecoveryReasonCode.PURE_TEXT_TRUNCATED);
    assertThat(failure.safeToContinue()).isTrue();
  }

  @Test
  @DisplayName("LENGTH + 空正文不可续写")
  void responseLengthWithoutTextIsNotContinuable() {
    ClassifiedProviderFailure failure =
        classifier.classifyResponse(
            "stub",
            "openai",
            new ProviderResponse("", List.of(), null, FinishReason.LENGTH),
            false);

    assertThat(failure.reasonCode()).isEqualTo(RecoveryReasonCode.EMPTY_TEXT_TRUNCATED);
    assertThat(failure.safeToContinue()).isFalse();
  }

  @Test
  @DisplayName("流式观察过工具分片或响应带工具调用时归残缺工具调用")
  void responseLengthWithToolCallIsIncomplete() {
    ClassifiedProviderFailure observed =
        classifier.classifyResponse(
            "stub",
            "openai",
            new ProviderResponse("正文", List.of(), null, FinishReason.LENGTH),
            true);
    ClassifiedProviderFailure withCall =
        classifier.classifyResponse(
            "stub",
            "openai",
            new ProviderResponse(
                "正文",
                List.of(new ToolCallRequest("c-1", "write_file", "{\"path\":")),
                null,
                FinishReason.LENGTH),
            false);

    assertThat(observed.reasonCode()).isEqualTo(RecoveryReasonCode.INCOMPLETE_TOOL_CALL);
    assertThat(observed.safeToContinue()).isFalse();
    assertThat(withCall.reasonCode()).isEqualTo(RecoveryReasonCode.INCOMPLETE_TOOL_CALL);
  }

  @Test
  @DisplayName("TOOL_CALLS 但缺少工具请求、或参数非完整 JSON 时拒绝")
  void incompleteToolCallsAreRejected() {
    ClassifiedProviderFailure missing =
        classifier.classifyResponse(
            "stub",
            "openai",
            new ProviderResponse("正文", List.of(), null, FinishReason.TOOL_CALLS),
            false);
    ClassifiedProviderFailure invalidJson =
        classifier.classifyResponse(
            "stub",
            "openai",
            new ProviderResponse(
                null,
                List.of(new ToolCallRequest("c-1", "write_file", "{\"path\":\"x\"")),
                null,
                FinishReason.TOOL_CALLS),
            false);

    assertThat(missing.reasonCode()).isEqualTo(RecoveryReasonCode.INCOMPLETE_TOOL_CALL);
    assertThat(invalidJson.reasonCode()).isEqualTo(RecoveryReasonCode.INCOMPLETE_TOOL_CALL);
  }

  @Test
  @DisplayName("正常 STOP / 完整 TOOL_CALLS / UNKNOWN 不产生恢复分类")
  void normalResponsesReturnNull() {
    assertThat(
            classifier.classifyResponse(
                "stub",
                "openai",
                new ProviderResponse("完成", List.of(), null, FinishReason.STOP),
                false))
        .isNull();
    assertThat(
            classifier.classifyResponse(
                "stub",
                "openai",
                new ProviderResponse(
                    null,
                    List.of(new ToolCallRequest("c-1", "write_file", "{\"path\":\"x\"}")),
                    null,
                    FinishReason.TOOL_CALLS),
                false))
        .isNull();
    assertThat(
            classifier.classifyResponse(
                "stub",
                "openai",
                new ProviderResponse("完成", List.of(), null, FinishReason.UNKNOWN),
                false))
        .isNull();
  }

  @Test
  @DisplayName("CONTENT_FILTER / ERROR 归不可恢复")
  void contentFilterAndErrorAreUnrecoverable() {
    ClassifiedProviderFailure filtered =
        classifier.classifyResponse(
            "stub",
            "openai",
            new ProviderResponse("", List.of(), null, FinishReason.CONTENT_FILTER),
            false);
    ClassifiedProviderFailure error =
        classifier.classifyResponse(
            "stub", "openai", new ProviderResponse("", List.of(), null, FinishReason.ERROR), false);

    assertThat(filtered.category()).isEqualTo(FailureCategory.UNRECOVERABLE);
    assertThat(error.category()).isEqualTo(FailureCategory.UNRECOVERABLE);
  }
}
