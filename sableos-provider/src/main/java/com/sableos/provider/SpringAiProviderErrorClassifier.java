package com.sableos.provider;

import com.alibaba.cloud.ai.dashscope.common.DashScopeException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.provider.FinishReason;
import com.sableos.core.provider.ProviderFailureException;
import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.recovery.ClassifiedProviderFailure;
import com.sableos.core.recovery.FailureCategory;
import com.sableos.core.recovery.ProviderErrorClassifier;
import com.sableos.core.recovery.RecoveryReasonCode;
import com.sableos.core.security.SensitiveDataSanitizer;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.http.HttpTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClientResponseException;

/**
 * OpenAI 兼容、DashScope 与 Mock 的确定性错误/截断分类器。
 *
 * <p>任何未显式命中可恢复规则的异常或响应一律归类为 {@link FailureCategory#UNRECOVERABLE}；绝不把上游原文直接写入事件或审计。
 */
public final class SpringAiProviderErrorClassifier implements ProviderErrorClassifier {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final int SAFE_MESSAGE_LIMIT = 256;
  private static final int RETRY_AFTER_HEADER_LIMIT = 64;
  private static final int RESET_HEADER_LIMIT = 32;
  private static final long MAX_HINT_SECONDS = 86_400L;
  private static final long MILLIS_PER_SECOND = 1000L;
  private static final int CAUSE_DEPTH_LIMIT = 12;
  private static final int HTTP_BAD_REQUEST = 400;
  private static final int HTTP_UNAUTHORIZED = 401;
  private static final int HTTP_FORBIDDEN = 403;
  private static final int HTTP_NOT_FOUND = 404;
  private static final int HTTP_REQUEST_TIMEOUT = 408;
  private static final int HTTP_PAYLOAD_TOO_LARGE = 413;
  private static final int HTTP_UNPROCESSABLE_ENTITY = 422;
  private static final int HTTP_TOO_MANY_REQUESTS = 429;
  private static final int HTTP_INTERNAL_SERVER_ERROR = 500;
  private static final String CODE_INVALID_PARAMETER = "invalidparameter";
  private static final Set<String> BILLING_CODES =
      Set.of(
          "insufficient_quota",
          "billing_hard_limit_reached",
          "arrearage",
          "quotaexhausted",
          "freetieronly");
  private static final Set<String> DASHSCOPE_RATE_LIMIT_CODES =
      Set.of("throttling", "throttling.ratequota", "throttling.allocationquota", "limitrequests");
  private static final Set<String> DASHSCOPE_CONTEXT_CODES =
      Set.of(CODE_INVALID_PARAMETER, "rangeerror");
  private static final Set<String> DASHSCOPE_AUTH_CODES =
      Set.of("invalidapikey", "accessdenied", "noapikeyexception");
  private static final Set<String> DASHSCOPE_NOT_FOUND_CODES =
      Set.of("modelnotfound", "invalidurl");
  private static final Set<String> DASHSCOPE_SERVER_CODES =
      Set.of("internalerror", "serviceunavailable");
  private static final Set<String> CONTEXT_LENGTH_CODES =
      Set.of("context_length_exceeded", "string_above_max_length");
  private static final Pattern NUMERIC_SECONDS = Pattern.compile("^\\d+(?:\\.\\d{1,3})?$");
  private static final Pattern GO_DURATION_PART = Pattern.compile("(\\d+(?:\\.\\d+)?)(ms|s|m|h)");
  private static final Pattern CONTEXT_WINDOW =
      Pattern.compile(
          "(?i)(?:maximum context length(?: is| of)?|context window(?: is| of)?)[^0-9]{0,20}(\\d+)");
  private static final Pattern MAX_LENGTH_MESSAGE =
      Pattern.compile(
          "(?i)maximum context length|context_length_exceeded|too many tokens|range of input length"
              + "|input length|exceeds the maximum");

  private final ProvidersProperties properties;
  private final SensitiveDataSanitizer sanitizer;
  private final Clock clock;
  private final ToolCallCompletenessValidator validator = new ToolCallCompletenessValidator();

  public SpringAiProviderErrorClassifier(
      ProvidersProperties properties, SensitiveDataSanitizer sanitizer, Clock clock) {
    this.properties = properties;
    this.sanitizer = sanitizer == null ? new SensitiveDataSanitizer(List.of()) : sanitizer;
    this.clock = clock == null ? Clock.systemUTC() : clock;
  }

  @Override
  public ClassifiedProviderFailure classifyFailure(
      String providerName, String providerType, Throwable error) {
    if (error == null) {
      return failure(
          FailureCategory.UNRECOVERABLE,
          null,
          null,
          RecoveryReasonCode.UNKNOWN_ERROR,
          "未知上游错误",
          false);
    }
    String type = resolveType(providerName, providerType);
    RestClientResponseException http = find(error, RestClientResponseException.class);
    if (http != null) {
      return fromHttp(
          type,
          http.getStatusCode().value(),
          headersOf(http.getResponseHeaders()),
          http.getResponseBodyAsString(),
          http.getMessage());
    }
    DashScopeException dash = find(error, DashScopeException.class);
    if (dash != null) {
      return fromDashScope(dash.getCode(), dash.getMessage(), null, Map.of(), "");
    }
    ClassifiedProviderFailure attached = findClassified(error);
    if (attached != null) {
      return attached;
    }
    if (isTransportFailure(error)) {
      return failure(
          FailureCategory.UNRECOVERABLE,
          null,
          null,
          RecoveryReasonCode.UPSTREAM_SERVER_OR_AMBIGUOUS_ERROR,
          sanitize(error.getMessage()),
          false);
    }
    return failure(
        FailureCategory.UNRECOVERABLE,
        null,
        null,
        RecoveryReasonCode.UNKNOWN_ERROR,
        sanitize(error.getMessage()),
        false);
  }

  @Override
  public ClassifiedProviderFailure classifyResponse(
      String providerName,
      String providerType,
      ProviderResponse response,
      boolean observedToolCallDeltaInStream) {
    if (response == null) {
      return null;
    }
    FinishReason finishReason = response.finishReason();
    List<ToolCallRequest> calls = response.toolCalls();
    boolean hasText = response.content() != null && !response.content().isBlank();
    if (finishReason == FinishReason.LENGTH) {
      if (observedToolCallDeltaInStream || !calls.isEmpty()) {
        return responseFailure(
            RecoveryReasonCode.INCOMPLETE_TOOL_CALL, "输出因最大长度截断且包含残缺工具调用", false);
      }
      if (!hasText) {
        return responseFailure(RecoveryReasonCode.EMPTY_TEXT_TRUNCATED, "输出因最大长度截断且正文为空", false);
      }
      return responseFailure(RecoveryReasonCode.PURE_TEXT_TRUNCATED, "输出因最大长度截断，可安全续写", true);
    }
    if (finishReason == FinishReason.CONTENT_FILTER || finishReason == FinishReason.ERROR) {
      return failure(
          FailureCategory.UNRECOVERABLE,
          null,
          null,
          RecoveryReasonCode.UPSTREAM_SERVER_OR_AMBIGUOUS_ERROR,
          "上游以 " + finishReason + " 结束响应",
          false);
    }
    if (finishReason == FinishReason.TOOL_CALLS && calls.isEmpty()) {
      return responseFailure(RecoveryReasonCode.INCOMPLETE_TOOL_CALL, "工具调用响应缺少完整工具请求", false);
    }
    if (!calls.isEmpty() && !validator.allComplete(calls, finishReason)) {
      return responseFailure(RecoveryReasonCode.INCOMPLETE_TOOL_CALL, "工具调用参数不是完整 JSON 对象", false);
    }
    return null;
  }

  @Override
  public ClassifiedProviderFailure classifyHttp(
      String providerName,
      String providerType,
      int statusCode,
      Map<String, List<String>> headers,
      String responseBody) {
    return fromHttp(
        resolveType(providerName, providerType), statusCode, headers, responseBody, null);
  }

  private ClassifiedProviderFailure fromHttp(
      String type,
      int status,
      Map<String, List<String>> headers,
      String body,
      String fallbackMessage) {
    ErrorDetails error = parseError(body);
    String code = error.effectiveCode();
    String errorType = error.type();
    String message = firstNonBlank(error.message(), fallbackMessage, "HTTP " + status);
    String normalizedCode = code == null ? "" : asciiLower(code);
    String normalizedType = errorType == null ? "" : asciiLower(errorType);
    if (BILLING_CODES.contains(normalizedCode) || BILLING_CODES.contains(normalizedType)) {
      String reportedCode = BILLING_CODES.contains(normalizedCode) ? code : errorType;
      return failure(
          FailureCategory.UNRECOVERABLE,
          status,
          reportedCode,
          RecoveryReasonCode.QUOTA_OR_BILLING_EXHAUSTED,
          safe(status, message),
          false);
    }
    if (ProvidersProperties.TYPE_DASHSCOPE.equals(type)) {
      ClassifiedProviderFailure dash = fromDashScope(code, message, status, headers, body);
      if (dash != null) {
        return dash;
      }
    }
    if (status == HTTP_TOO_MANY_REQUESTS) {
      ParsedWait wait = parseWait(headers);
      return rateLimit(status, code, wait, safe(status, message));
    }
    if (status == HTTP_PAYLOAD_TOO_LARGE
        || isContextTooLong(code, message, error.contextWindowTokens())) {
      return failure(
          FailureCategory.CONTEXT_TOO_LONG,
          status,
          code,
          RecoveryReasonCode.CONTEXT_TOO_LONG_COMPRESSING,
          safe(status, message),
          false,
          error.contextWindowTokens());
    }
    return unrecoverableHttp(status, code, message);
  }

  private ClassifiedProviderFailure unrecoverableHttp(int status, String code, String message) {
    RecoveryReasonCode reason;
    if (status == HTTP_UNAUTHORIZED || status == HTTP_FORBIDDEN) {
      reason = RecoveryReasonCode.AUTH_OR_PERMISSION_ERROR;
    } else if (status == HTTP_NOT_FOUND
        || status == HTTP_BAD_REQUEST
        || status == HTTP_UNPROCESSABLE_ENTITY) {
      reason = RecoveryReasonCode.INVALID_REQUEST_OR_SCHEMA;
    } else if (status == HTTP_REQUEST_TIMEOUT || status >= HTTP_INTERNAL_SERVER_ERROR) {
      reason = RecoveryReasonCode.UPSTREAM_SERVER_OR_AMBIGUOUS_ERROR;
    } else {
      reason = RecoveryReasonCode.UNKNOWN_ERROR;
    }
    return failure(
        FailureCategory.UNRECOVERABLE, status, code, reason, safe(status, message), false);
  }

  private ClassifiedProviderFailure fromDashScope(
      String code, String message, Integer status, Map<String, List<String>> headers, String body) {
    String dashCode = code == null ? "" : code.trim();
    String lower = asciiLower(dashCode);
    if (DASHSCOPE_RATE_LIMIT_CODES.contains(lower)) {
      ParsedWait wait = parseWait(headers);
      return rateLimit(
          status, dashCode, wait, safe(status, firstNonBlank(message, "DashScope 限流")));
    }
    if (BILLING_CODES.contains(lower)) {
      return failure(
          FailureCategory.UNRECOVERABLE,
          status,
          dashCode,
          RecoveryReasonCode.QUOTA_OR_BILLING_EXHAUSTED,
          safe(status, firstNonBlank(message, "DashScope 配额耗尽")),
          false);
    }
    ErrorDetails error = parseError(body);
    Integer reported = error.contextWindowTokens();
    if (DASHSCOPE_CONTEXT_CODES.contains(lower) && matchesContext(message)) {
      return failure(
          FailureCategory.CONTEXT_TOO_LONG,
          status,
          dashCode,
          RecoveryReasonCode.CONTEXT_TOO_LONG_COMPRESSING,
          safe(status, firstNonBlank(message, "DashScope 输入超长")),
          false,
          reported);
    }
    if (DASHSCOPE_AUTH_CODES.contains(lower)) {
      return failure(
          FailureCategory.UNRECOVERABLE,
          status,
          dashCode,
          RecoveryReasonCode.AUTH_OR_PERMISSION_ERROR,
          safe(status, firstNonBlank(message, "DashScope 鉴权失败")),
          false);
    }
    if (DASHSCOPE_NOT_FOUND_CODES.contains(lower)) {
      return failure(
          FailureCategory.UNRECOVERABLE,
          status,
          dashCode,
          RecoveryReasonCode.INVALID_REQUEST_OR_SCHEMA,
          safe(status, firstNonBlank(message, "DashScope 模型或端点不存在")),
          false);
    }
    if (DASHSCOPE_SERVER_CODES.contains(lower)) {
      return failure(
          FailureCategory.UNRECOVERABLE,
          status,
          dashCode,
          RecoveryReasonCode.UPSTREAM_SERVER_OR_AMBIGUOUS_ERROR,
          safe(status, firstNonBlank(message, "DashScope 服务不可用")),
          false);
    }
    if (status != null && status == HTTP_TOO_MANY_REQUESTS) {
      ParsedWait wait = parseWait(headers);
      return rateLimit(
          status, dashCode, wait, safe(status, firstNonBlank(message, "DashScope 限流")));
    }
    return null;
  }

  private ClassifiedProviderFailure rateLimit(
      Integer status, String code, ParsedWait wait, String message) {
    return new ClassifiedProviderFailure(
        FailureCategory.RATE_LIMIT,
        status,
        code,
        wait.value(),
        wait.present(),
        null,
        false,
        wait.present()
            ? RecoveryReasonCode.RATE_LIMIT_RETRY_AFTER
            : RecoveryReasonCode.RATE_LIMIT_MISSING_HINT_BOUNDED_WAIT,
        message);
  }

  private ClassifiedProviderFailure responseFailure(
      RecoveryReasonCode reason, String message, boolean safeToContinue) {
    return new ClassifiedProviderFailure(
        FailureCategory.OUTPUT_TRUNCATED,
        null,
        null,
        null,
        false,
        null,
        safeToContinue,
        reason,
        sanitize(message));
  }

  private ClassifiedProviderFailure failure(
      FailureCategory category,
      Integer status,
      String code,
      RecoveryReasonCode reason,
      String message,
      boolean safeToContinue) {
    return failure(category, status, code, reason, message, safeToContinue, null);
  }

  private ClassifiedProviderFailure failure(
      FailureCategory category,
      Integer status,
      String code,
      RecoveryReasonCode reason,
      String message,
      boolean safeToContinue,
      Integer reportedWindow) {
    return new ClassifiedProviderFailure(
        category,
        status,
        code,
        null,
        false,
        reportedWindow,
        safeToContinue,
        reason,
        sanitize(message));
  }

  private static boolean isContextTooLong(String code, String message, Integer reportedWindow) {
    String normalized = code == null ? "" : asciiLower(code);
    if (CONTEXT_LENGTH_CODES.contains(normalized)) {
      return true;
    }
    boolean genericContextCode = normalized.isEmpty() || CODE_INVALID_PARAMETER.equals(normalized);
    return genericContextCode && (matchesContext(message) || reportedWindow != null);
  }

  private static boolean matchesContext(String message) {
    return message != null && MAX_LENGTH_MESSAGE.matcher(message).find();
  }

  private ParsedWait parseWait(Map<String, List<String>> headers) {
    String retryAfter = header(headers, "Retry-After", RETRY_AFTER_HEADER_LIMIT);
    Duration parsed = parseRetryAfter(retryAfter);
    if (parsed != null) {
      return new ParsedWait(parsed, true);
    }
    Duration requests =
        parseGoDuration(header(headers, "x-ratelimit-reset-requests", RESET_HEADER_LIMIT));
    Duration tokens =
        parseGoDuration(header(headers, "x-ratelimit-reset-tokens", RESET_HEADER_LIMIT));
    Duration best = null;
    if (requests != null) {
      best = requests;
    }
    if (tokens != null && isLater(tokens, best)) {
      best = tokens;
    }
    return new ParsedWait(best, best != null);
  }

  private static boolean isLater(Duration candidate, Duration current) {
    return current == null || candidate.compareTo(current) > 0;
  }

  private Duration parseRetryAfter(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    String value = raw.trim();
    if (NUMERIC_SECONDS.matcher(value).matches()) {
      try {
        BigDecimal seconds = new BigDecimal(value);
        if (seconds.compareTo(BigDecimal.valueOf(MAX_HINT_SECONDS)) > 0) {
          return Duration.ofSeconds(MAX_HINT_SECONDS + 1);
        }
        long millis =
            seconds
                .multiply(BigDecimal.valueOf(MILLIS_PER_SECOND))
                .setScale(0, RoundingMode.CEILING)
                .longValueExact();
        return Duration.ofMillis(millis);
      } catch (ArithmeticException | NumberFormatException invalid) {
        return null;
      }
    }
    try {
      ZonedDateTime target = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME);
      Duration wait = Duration.between(clock.instant(), target.toInstant());
      if (wait.isNegative()) {
        return Duration.ZERO;
      }
      if (wait.compareTo(Duration.ofSeconds(MAX_HINT_SECONDS)) > 0) {
        return Duration.ofSeconds(MAX_HINT_SECONDS + 1);
      }
      return wait;
    } catch (DateTimeParseException invalid) {
      return null;
    }
  }

  private static Duration parseGoDuration(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    String value = raw.trim();
    Matcher matcher = GO_DURATION_PART.matcher(value);
    BigDecimal millis = BigDecimal.ZERO;
    int last = 0;
    boolean matched = false;
    while (matcher.find()) {
      if (matcher.start() != last) {
        return null;
      }
      BigDecimal amount = new BigDecimal(matcher.group(1));
      millis = millis.add(amount.multiply(unitMillis(matcher.group(2))));
      last = matcher.end();
      matched = true;
    }
    if (!matched || last != value.length()) {
      return null;
    }
    if (millis.compareTo(BigDecimal.valueOf(MAX_HINT_SECONDS * MILLIS_PER_SECOND)) > 0) {
      return Duration.ofSeconds(MAX_HINT_SECONDS + 1);
    }
    return Duration.ofMillis(millis.setScale(0, RoundingMode.CEILING).longValueExact());
  }

  private static BigDecimal unitMillis(String unit) {
    return switch (unit) {
      case "ms" -> BigDecimal.ONE;
      case "s" -> BigDecimal.valueOf(MILLIS_PER_SECOND);
      case "m" -> BigDecimal.valueOf(60_000L);
      default -> BigDecimal.valueOf(3_600_000L);
    };
  }

  private static String header(Map<String, List<String>> headers, String name, int limit) {
    if (headers == null || headers.isEmpty()) {
      return null;
    }
    String expected = asciiLower(name);
    for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
      if (entry.getKey() == null || !asciiLower(entry.getKey()).equals(expected)) {
        continue;
      }
      List<String> values = entry.getValue();
      if (values == null || values.isEmpty()) {
        return null;
      }
      String value = values.get(0);
      if (value == null) {
        return null;
      }
      String trimmed = value.trim();
      return trimmed.length() > limit ? null : trimmed;
    }
    return null;
  }

  /** 错误码与头部名都是 ASCII：逐字符折叠，避免 Unicode 大小写映射（SpotBugs IMPROPER_UNICODE）。 */
  private static String asciiLower(String value) {
    StringBuilder lowered = new StringBuilder(value.length());
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      lowered.append(c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c);
    }
    return lowered.toString();
  }

  private static Map<String, List<String>> headersOf(HttpHeaders headers) {
    Map<String, List<String>> map = new LinkedHashMap<>();
    if (headers != null) {
      headers.forEach(
          (key, values) -> map.put(key, values == null ? List.of() : List.copyOf(values)));
    }
    return map;
  }

  private static ErrorDetails parseError(String body) {
    if (body == null || body.isBlank()) {
      return ErrorDetails.EMPTY;
    }
    try {
      JsonNode root = JSON.readTree(body);
      JsonNode error = root.path("error");
      JsonNode source = error.isObject() ? error : root;
      String code = text(source, "code");
      String type = text(source, "type");
      String message = text(source, "message");
      Integer window =
          intOrNull(source, "context_window") != null
              ? intOrNull(source, "context_window")
              : intOrNull(error, "context_window");
      if (window == null) {
        Matcher matcher = CONTEXT_WINDOW.matcher(message == null ? "" : message);
        if (matcher.find()) {
          try {
            window = Integer.valueOf(matcher.group(1));
          } catch (NumberFormatException invalid) {
            window = null;
          }
        }
      }
      return new ErrorDetails(code, type, message, window);
    } catch (IOException invalid) {
      return new ErrorDetails(null, null, null, null);
    }
  }

  private static String text(JsonNode node, String field) {
    if (node == null || !node.hasNonNull(field)) {
      return null;
    }
    String value = node.path(field).asText(null);
    return value == null || value.isBlank() ? null : value;
  }

  private static Integer intOrNull(JsonNode node, String field) {
    if (node == null || !node.path(field).isNumber()) {
      return null;
    }
    return node.path(field).asInt();
  }

  private String resolveType(String providerName, String providerType) {
    if (providerType != null && !providerType.isBlank()) {
      return providerType;
    }
    if (properties != null) {
      for (ProvidersProperties.Provider provider : properties.providers()) {
        if (provider.name().equals(providerName)) {
          return provider.effectiveType();
        }
      }
    }
    return ProvidersProperties.TYPE_OPENAI;
  }

  private static <T extends Throwable> T find(Throwable error, Class<T> type) {
    Throwable current = error;
    for (int depth = 0; current != null && depth < CAUSE_DEPTH_LIMIT; depth++) {
      if (type.isInstance(current)) {
        return type.cast(current);
      }
      current = current.getCause();
    }
    return null;
  }

  private static ClassifiedProviderFailure findClassified(Throwable error) {
    Throwable current = error;
    for (int depth = 0; current != null && depth < CAUSE_DEPTH_LIMIT; depth++) {
      if (current instanceof ProviderFailureException providerFailure
          && providerFailure.classifiedFailure() != null) {
        return providerFailure.classifiedFailure();
      }
      current = current.getCause();
    }
    return null;
  }

  private static boolean isTransportFailure(Throwable error) {
    Throwable current = error;
    for (int depth = 0; current != null && depth < CAUSE_DEPTH_LIMIT; depth++) {
      if (current instanceof IOException
          || current instanceof HttpTimeoutException
          || current instanceof java.net.ConnectException
          || current instanceof java.util.concurrent.TimeoutException) {
        return true;
      }
      current = current.getCause();
    }
    return false;
  }

  private String safe(int status, String message) {
    String detail = message == null || message.isBlank() ? "" : ": " + message;
    return sanitize("HTTP " + status + detail);
  }

  private String sanitize(String raw) {
    String text = raw == null ? "" : sanitizer.sanitize(raw).text();
    text = text.replaceAll("[\r\n]", "_");
    if (text.length() > SAFE_MESSAGE_LIMIT) {
      return text.substring(0, SAFE_MESSAGE_LIMIT);
    }
    return text;
  }

  private static String firstNonBlank(String first, String second, String third) {
    if (first != null && !first.isBlank()) {
      return first;
    }
    if (second != null && !second.isBlank()) {
      return second;
    }
    return third;
  }

  private static String firstNonBlank(String first, String second) {
    return firstNonBlank(first, second, null);
  }

  private record ErrorDetails(
      String code, String type, String message, Integer contextWindowTokens) {
    private static final ErrorDetails EMPTY = new ErrorDetails(null, null, null, null);

    private String effectiveCode() {
      return code == null ? type : code;
    }
  }

  private record ParsedWait(Duration value, boolean present) {}
}
