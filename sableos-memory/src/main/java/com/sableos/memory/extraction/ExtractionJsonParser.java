package com.sableos.memory.extraction;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.memory.MemoryCategory;
import com.sableos.core.memory.MemoryFactScope;
import java.util.ArrayList;
import java.util.List;

/**
 * 提取响应解析器（027）：把模型返回的 JSON 数组解析为候选草案。
 *
 * <p>容错优先：容忍前后多余文本（截取第一个 {@code [} 到最后一个 {@code ]}）、未知分类退回 {@code FACT}、未知 scope 退回 {@code
 * ARCHIVAL}、空白摘要丢弃。任何解析失败都返回空列表，绝不抛异常。
 */
final class ExtractionJsonParser {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private ExtractionJsonParser() {}

  static List<ExtractedFact> parse(String response) {
    if (response == null || response.isBlank()) {
      return List.of();
    }
    int start = response.indexOf('[');
    int end = response.lastIndexOf(']');
    if (start < 0 || end <= start) {
      return List.of();
    }
    String json = response.substring(start, end + 1);
    JsonNode array;
    try {
      array = MAPPER.readTree(json);
    } catch (com.fasterxml.jackson.core.JsonProcessingException malformed) {
      return List.of();
    }
    if (array == null || !array.isArray()) {
      return List.of();
    }
    List<ExtractedFact> facts = new ArrayList<>(array.size());
    for (JsonNode node : array) {
      String summary = node.path("summary").asText("").strip();
      if (summary.isEmpty()) {
        continue;
      }
      facts.add(
          new ExtractedFact(
              summary,
              parseCategory(node.path("category").asText(null)),
              parseScope(node.path("scope").asText(null)),
              node.path("ttlDays").isNumber() ? node.path("ttlDays").asInt() : null));
    }
    return List.copyOf(facts);
  }

  private static MemoryCategory parseCategory(String value) {
    if (value == null || value.isBlank()) {
      return MemoryCategory.FACT;
    }
    try {
      return MemoryCategory.valueOf(value.strip().toUpperCase(java.util.Locale.ROOT));
    } catch (IllegalArgumentException unknown) {
      return MemoryCategory.FACT;
    }
  }

  private static MemoryFactScope parseScope(String value) {
    if (value == null || value.isBlank()) {
      return MemoryFactScope.ARCHIVAL;
    }
    try {
      return MemoryFactScope.valueOf(value.strip().toUpperCase(java.util.Locale.ROOT));
    } catch (IllegalArgumentException unknown) {
      return MemoryFactScope.ARCHIVAL;
    }
  }
}
