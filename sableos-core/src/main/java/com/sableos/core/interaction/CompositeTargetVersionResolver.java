package com.sableos.core.interaction;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.security.SensitiveDataSanitizer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;

/** 按工具名路由具体解析器；未命中时提供规范化参数哈希兜底。 */
public final class CompositeTargetVersionResolver implements TargetVersionResolver {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final List<TargetVersionResolver> delegates;
  private final SensitiveDataSanitizer sanitizer;

  public CompositeTargetVersionResolver(
      List<TargetVersionResolver> delegates, SensitiveDataSanitizer sanitizer) {
    this.delegates = delegates == null ? List.of() : List.copyOf(delegates);
    this.sanitizer = sanitizer == null ? new SensitiveDataSanitizer(List.of()) : sanitizer;
  }

  @Override
  public boolean supports(String toolName) {
    return true;
  }

  @Override
  public Optional<ResolvedTarget> resolve(String toolName, String rawArgumentsJson) {
    TargetVersionResolver delegate = delegateFor(toolName);
    if (delegate != null) {
      return delegate.resolve(toolName, rawArgumentsJson);
    }
    return fallback(toolName, rawArgumentsJson);
  }

  @Override
  public Optional<ApprovalResolution> resolveForApproval(String toolName, String rawArgumentsJson) {
    TargetVersionResolver delegate = delegateFor(toolName);
    if (delegate != null) {
      return delegate.resolveForApproval(toolName, rawArgumentsJson);
    }
    return fallback(toolName, rawArgumentsJson).map(target -> new ApprovalResolution(target, null));
  }

  private TargetVersionResolver delegateFor(String toolName) {
    for (TargetVersionResolver resolver : delegates) {
      if (resolver.supports(toolName)) {
        return resolver;
      }
    }
    return null;
  }

  private Optional<ResolvedTarget> fallback(String toolName, String rawArgumentsJson) {
    String hash = paramsHash(toolName, rawArgumentsJson);
    SensitiveDataSanitizer.ToolArgumentSummary summary =
        sanitizer.summarizeArguments(toolName, rawArgumentsJson);
    String preview = summary.preview() == null ? "" : summary.preview();
    return Optional.of(
        new ResolvedTarget(
            toolName, toolName, toolName, "args:" + hash, hash, preview, summary.redacted()));
  }

  /**
   * 工具入参的规范化参数指纹（022 {@code paramsHash} 口径的唯一实现）。
   *
   * <p>对按键名递归排序、去多余空白后的规范 JSON 计算 {@code sha256(toolName + "|" + canonical)}。审批绑定用它判定「参数任何
   * 键值篡改必被检出」，035 的重复失败判定也复用它来判「等价参数」——两处必须是同一算法，否则同一个调用在审批与重复失败两处 会得到不同指纹。
   *
   * @param toolName 工具名
   * @param rawArgumentsJson 模型给出的原始参数 JSON（可空、可非法）
   * @return 64 位小写十六进制摘要
   */
  public static String paramsHash(String toolName, String rawArgumentsJson) {
    return sha256(toolName + "|" + canonicalJson(rawArgumentsJson));
  }

  public static String canonicalJson(String rawArgumentsJson) {
    if (rawArgumentsJson == null || rawArgumentsJson.isBlank()) {
      return "{}";
    }
    try {
      JsonNode node = MAPPER.readTree(rawArgumentsJson);
      return MAPPER.writeValueAsString(sort(node));
    } catch (JsonProcessingException ignored) {
      return rawArgumentsJson;
    }
  }

  private static JsonNode sort(JsonNode node) {
    if (node.isObject()) {
      TreeMap<String, JsonNode> sorted = new TreeMap<>();
      Iterator<String> names = node.fieldNames();
      while (names.hasNext()) {
        String name = names.next();
        sorted.put(name, sort(node.get(name)));
      }
      return MAPPER.valueToTree(sorted);
    }
    if (node.isArray()) {
      List<JsonNode> items = new ArrayList<>();
      node.forEach(item -> items.add(sort(item)));
      return MAPPER.valueToTree(items);
    }
    return node;
  }

  public static String sha256(String value) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
      StringBuilder hex = new StringBuilder(bytes.length * 2);
      for (byte b : bytes) {
        hex.append(String.format("%02x", b));
      }
      return hex.toString();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 不可用", e);
    }
  }
}
