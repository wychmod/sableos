package com.sableos.core.security;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.tool.ToolResult;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 进度事件和错误文本的脱敏。已配置密钥按字面量替换，常见凭据模式再扫一遍。
 *
 * <p>日志入口最后一步固定为 {@code replaceAll("[\\r\\n]", "_")}，让 findsecbugs 能认出 CRLF 净化。
 */
public final class SensitiveDataSanitizer {

  public static final String REDACTED = "[REDACTED]";
  private static final int ARGUMENT_PREVIEW_LIMIT = 120;
  private static final int RESULT_SUMMARY_LIMIT = 240;
  private static final int MIN_SECRET_LENGTH = 6;

  private static final Pattern[] PATTERNS =
      new Pattern[] {
        Pattern.compile("(?i)authorization:\\s*bearer\\s+\\S+"),
        Pattern.compile("sk-[A-Za-z0-9_\\-]{12,}"),
        Pattern.compile("gh[pousr]_[A-Za-z0-9]{16,}"),
        Pattern.compile("AKIA[0-9A-Z]{16}"),
        Pattern.compile(
            "(?i)(api[_-]?key|secret|token|password|passwd|access[_-]?key)\\s*[:=]\\s*[\"']?[^\\s\"',;}{]+"),
        Pattern.compile("://[^\\s/@:]+:[^\\s/@]+@"),
        Pattern.compile(
            "-----BEGIN [A-Z ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z ]*PRIVATE KEY-----")
      };

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final List<String> secrets;

  public SensitiveDataSanitizer(Collection<String> configuredSecrets) {
    List<String> accepted = new ArrayList<>();
    if (configuredSecrets != null) {
      for (String secret : configuredSecrets) {
        if (secret != null && secret.length() >= MIN_SECRET_LENGTH) {
          accepted.add(secret);
        }
      }
    }
    accepted.sort(Comparator.comparingInt(String::length).reversed());
    this.secrets = List.copyOf(accepted);
  }

  /** 脱敏任意文本。 */
  public SanitizeResult sanitize(String raw) {
    if (raw == null || raw.isEmpty()) {
      return new SanitizeResult(raw == null ? "" : raw, false);
    }
    String current = raw;
    boolean redacted = false;
    for (String secret : secrets) {
      if (current.contains(secret)) {
        current = current.replace(secret, REDACTED);
        redacted = true;
      }
    }
    for (Pattern pattern : PATTERNS) {
      String replaced = pattern.matcher(current).replaceAll(REDACTED);
      if (!replaced.equals(current)) {
        redacted = true;
        current = replaced;
      }
    }
    return new SanitizeResult(current, redacted);
  }

  /** 脱敏后再做 CRLF 净化，供日志使用。 */
  public String sanitizeForLog(String raw) {
    String text = sanitize(raw).text();
    return text.replaceAll("[\r\n]", "_");
  }

  /**
   * 追加若干运行时密钥，返回新实例。
   *
   * <p>{@code env:} 凭据无法在启动时枚举（不知道哪个变量名会被引用），因此 028 的 MCP 客户端在每次连接前 把该服务实际解析出的 secret 追加进来，保证远端回显的
   * token 也能被字面替换。本方法不改原实例。
   */
  public SensitiveDataSanitizer withAdditionalSecrets(Collection<String> extra) {
    if (extra == null || extra.isEmpty()) {
      return this;
    }
    List<String> merged = new ArrayList<>(secrets);
    merged.addAll(extra);
    return new SensitiveDataSanitizer(merged);
  }

  /** 工具开始事件的参数摘要。只保留顶层键和截断后的预览。 */
  public ToolArgumentSummary summarizeArguments(String toolName, String argumentsJson) {
    List<String> keys = new ArrayList<>();
    String rawPreview = argumentsJson == null ? "" : argumentsJson;
    try {
      if (argumentsJson != null && !argumentsJson.isBlank()) {
        JsonNode node = MAPPER.readTree(argumentsJson);
        if (node.isObject()) {
          node.fieldNames().forEachRemaining(keys::add);
          StringBuilder builder = new StringBuilder();
          for (String key : keys) {
            if (builder.length() > 0) {
              builder.append(' ');
            }
            JsonNode value = node.get(key);
            builder.append(key).append('=').append(value.asText());
          }
          rawPreview = builder.toString();
        }
      }
    } catch (JsonProcessingException ignored) {
      rawPreview = argumentsJson;
    }
    SanitizeResult sanitized = sanitize(rawPreview);
    String preview = limit(collapse(sanitized.text()), ARGUMENT_PREVIEW_LIMIT).text();
    boolean redacted = sanitized.redacted() || !preview.equals(collapse(sanitized.text()));
    return new ToolArgumentSummary(List.copyOf(keys), preview, redacted || sanitized.redacted());
  }

  /** 工具结束事件的安全摘要。不回传原文。 */
  public ToolResultSummary summarizeToolResult(String toolName, ToolResult result) {
    String raw;
    if (result == null) {
      raw = "";
    } else if (result.success()) {
      raw = result.content() == null ? "" : result.content();
    } else {
      raw = result.errorMessage() == null ? "" : result.errorMessage();
    }
    SanitizeResult sanitized = sanitize(raw);
    String collapsed = collapse(sanitized.text());
    Limited limited = limit(collapsed, RESULT_SUMMARY_LIMIT);
    return new ToolResultSummary(limited.text(), limited.truncated(), sanitized.redacted());
  }

  /** 截断到最多 max 个字符，并标明是否截断。 */
  public static String truncate(String value, int max) {
    return limit(value == null ? "" : value, max).text();
  }

  private static String collapse(String value) {
    if (value == null || value.isEmpty()) {
      return "";
    }
    return value.replaceAll("\\s+", " ").trim();
  }

  private static Limited limit(String value, int max) {
    if (value.length() <= max) {
      return new Limited(value, false);
    }
    return new Limited(value.substring(0, max), true);
  }

  private record Limited(String text, boolean truncated) {}

  /** 脱敏结果。 */
  public record SanitizeResult(String text, boolean redacted) {}

  /** 工具参数摘要。 */
  @SuppressFBWarnings(
      value = {"EI_EXPOSE_REP", "EI_EXPOSE_REP2"},
      justification = "keys 在构造时已经 List.copyOf，访问器返回不可变列表。")
  public record ToolArgumentSummary(List<String> keys, String preview, boolean redacted) {}

  /** 工具结果摘要。 */
  public record ToolResultSummary(String summary, boolean truncated, boolean redacted) {}
}
