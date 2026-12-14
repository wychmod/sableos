package com.sableos.core.checkpoint.verify;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;

/**
 * 从 048 的最小化参数摘要里取回核对所需的<b>目标</b>（058）。
 *
 * <p>最小化口径保留的字段恰好是核对要用的：文件路径 {@code path}、命令 {@code executable} + {@code arguments}、 URL {@code
 * url}。正文（文件内容、替换文本、请求体）一律不在摘要里，本类也不猜。
 */
final class MinimizedArgs {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private MinimizedArgs() {}

  /** 文件工具的目标路径；无路径或摘要不可解析时返回 null。 */
  static String path(String argumentsSummary) {
    JsonNode node = parse(argumentsSummary);
    return node == null ? null : text(node, "path");
  }

  /** 命令工具的可执行文件；无该字段时返回 null。 */
  static String executable(String argumentsSummary) {
    JsonNode node = parse(argumentsSummary);
    return node == null ? null : text(node, "executable");
  }

  /** 命令参数；无该字段时返回空表（不是 null，方便直接交给沙箱）。 */
  static List<String> arguments(String argumentsSummary) {
    JsonNode node = parse(argumentsSummary);
    if (node == null) {
      return List.of();
    }
    JsonNode array = node.get("arguments");
    if (array == null || !array.isArray()) {
      return List.of();
    }
    List<String> values = new ArrayList<>(array.size());
    for (JsonNode item : array) {
      if (item != null && item.isValueNode()) {
        values.add(item.asText());
      }
    }
    return List.copyOf(values);
  }

  /** HTTP 目标；无该字段时返回 null。 */
  static String url(String argumentsSummary) {
    JsonNode node = parse(argumentsSummary);
    return node == null ? null : text(node, "url");
  }

  private static JsonNode parse(String argumentsSummary) {
    if (argumentsSummary == null || argumentsSummary.isBlank()) {
      return null;
    }
    try {
      JsonNode node = MAPPER.readTree(argumentsSummary);
      return node != null && node.isObject() ? node : null;
    } catch (JsonProcessingException malformed) {
      return null;
    }
  }

  private static String text(JsonNode node, String field) {
    JsonNode value = node.get(field);
    return value != null && value.isTextual() && !value.asText().isBlank() ? value.asText() : null;
  }
}
