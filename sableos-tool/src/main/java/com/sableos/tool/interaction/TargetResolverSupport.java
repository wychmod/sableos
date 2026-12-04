package com.sableos.tool.interaction;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.interaction.CompositeTargetVersionResolver;
import java.util.List;

/** 目标解析共用的小工具：解析 JSON、取字段、生成参数摘要。 */
final class TargetResolverSupport {

  static final ObjectMapper MAPPER = new ObjectMapper();

  private TargetResolverSupport() {}

  static JsonNode parse(String json) {
    if (json == null || json.isBlank()) {
      return MAPPER.createObjectNode();
    }
    try {
      return MAPPER.readTree(json);
    } catch (JsonProcessingException ignored) {
      return MAPPER.createObjectNode();
    }
  }

  static String text(JsonNode node, String field) {
    if (node == null) {
      return null;
    }
    JsonNode value = node.path(field);
    return value.isTextual() ? value.asText() : null;
  }

  static String paramsHash(String toolName, String argsJson) {
    return CompositeTargetVersionResolver.sha256(
        toolName + "|" + CompositeTargetVersionResolver.canonicalJson(argsJson));
  }

  static String hash(String value) {
    return CompositeTargetVersionResolver.sha256(value);
  }

  static String listText(JsonNode node, String field) {
    JsonNode value = node == null ? null : node.path(field);
    if (value == null || !value.isArray()) {
      return "";
    }
    StringBuilder text = new StringBuilder();
    for (JsonNode item : value) {
      if (text.length() > 0) {
        text.append(' ');
      }
      text.append(item.asText());
    }
    return text.toString();
  }

  static String stripQuery(String url) {
    if (url == null) {
      return "";
    }
    int query = url.indexOf('?');
    return query < 0 ? url : url.substring(0, query);
  }

  static List<String> list(JsonNode node, String field) {
    JsonNode value = node == null ? null : node.path(field);
    if (value == null || !value.isArray()) {
      return List.of();
    }
    java.util.ArrayList<String> result = new java.util.ArrayList<>();
    value.forEach(item -> result.add(item.asText()));
    return result;
  }
}
