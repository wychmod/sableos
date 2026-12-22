package com.sableos.web.api.dto;

import com.sableos.persona.PersonaDraft;
import java.util.List;
import java.util.Map;

/**
 * 新建 / 更新自定义人格。
 *
 * <p>{@code content} 非空时按完整 PERSONA.md 解析；否则使用结构化字段。两种形态共用同一 Schema 与安全校验。
 */
public record UpsertPersonaRequest(
    String id,
    String name,
    String category,
    String summary,
    List<String> tags,
    Integer version,
    List<String> recommendedTools,
    Map<String, Object> recommendedSettings,
    String body,
    String content) {

  public UpsertPersonaRequest {
    tags = tags == null ? null : List.copyOf(tags);
    recommendedTools = recommendedTools == null ? null : List.copyOf(recommendedTools);
    recommendedSettings = recommendedSettings == null ? null : Map.copyOf(recommendedSettings);
  }

  public PersonaDraft toDraft(String pathId) {
    String effectiveId = (id == null || id.isBlank()) ? pathId : id.trim();
    return new PersonaDraft(
        effectiveId,
        name,
        category,
        summary,
        tags,
        version == null ? 1 : version,
        recommendedTools,
        recommendedSettings,
        body);
  }
}
