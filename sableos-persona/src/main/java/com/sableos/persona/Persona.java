package com.sableos.persona;

import java.util.List;
import java.util.Map;

/**
 * 一个可检索、可复制实例化的人格模板。
 *
 * @param id 稳定标识，同时决定自定义目录名
 * @param name 展示名（不参与目录定位）
 * @param category 分类
 * @param summary 一句话摘要
 * @param tags 检索标签
 * @param version 模板版本
 * @param recommendedTools 推荐工具；实例化时不会自动授权
 * @param recommendedSettings 推荐运行参数
 * @param body 复制到 AGENT.md 的任务指令正文
 * @param source 内置或自定义
 * @param readonly 内置恒为 true
 */
public record Persona(
    String id,
    String name,
    String category,
    String summary,
    List<String> tags,
    int version,
    List<String> recommendedTools,
    Map<String, Object> recommendedSettings,
    String body,
    PersonaSource source,
    boolean readonly) {

  public Persona {
    tags = tags == null ? List.of() : List.copyOf(tags);
    recommendedTools = recommendedTools == null ? List.of() : List.copyOf(recommendedTools);
    recommendedSettings = recommendedSettings == null ? Map.of() : Map.copyOf(recommendedSettings);
  }
}
