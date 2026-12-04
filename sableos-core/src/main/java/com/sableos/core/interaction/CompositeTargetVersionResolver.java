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
    for (TargetVersionResolver resolver : delegates) {
      if (resolver.supports(toolName)) {
        return resolver.resolve(toolName, rawArgumentsJson);
      }
    }
    return fallback(toolName, rawArgumentsJson);
  }

  private Optional<ResolvedTarget> fallback(String toolName, String rawArgumentsJson) {
    String canonical = canonicalJson(rawArgumentsJson);
    String hash = sha256(toolName + "|" + canonical);
    SensitiveDataSanitizer.ToolArgumentSummary summary =
        sanitizer.summarizeArguments(toolName, rawArgumentsJson);
    String preview = summary.preview() == null ? "" : summary.preview();
    return Optional.of(
        new ResolvedTarget(
            toolName, toolName, toolName, "args:" + hash, hash, preview, summary.redacted()));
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
