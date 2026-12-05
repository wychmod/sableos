package com.sableos.memory.extraction;

import java.util.List;

/**
 * 记忆提取提示词模板与响应解析器（027）。
 *
 * <p>提示词明确区分「值得长期保留的持久偏好 / 项目约定」与「一次性请求」，并要求模型只输出一行一条的紧凑 JSON 数组，便于确定性解析。
 */
final class ExtractionPromptTemplates {

  /** 提取提示词前言。 */
  static final String INSTRUCTION =
      "你是长期记忆提取器。请从下方对话中找出值得长期保留的事实，只保留两类："
          + "（1）用户的持久偏好；（2）稳定的项目 / 团队约定或硬性约束。"
          + "以下内容一律不要提取：一次性请求、临时任务、寒暄、模型自己的推测、与长期偏好无关的细节。"
          + "输出严格的 JSON 数组，每个元素形如 "
          + "{\"summary\":\"一句话事实\",\"category\":\"PREFERENCE|CONVENTION|FACT|CONSTRAINT|OTHER\","
          + "\"scope\":\"CORE|ARCHIVAL\",\"ttlDays\":<整数或null>}。"
          + "没有可提取内容时输出 []。除 JSON 数组外不要输出任何其它文本。";

  private ExtractionPromptTemplates() {}

  /** 拼装完整提示词：指令 + 上限 + 对话正文。 */
  static String build(String conversation, int maxCandidates) {
    StringBuilder prompt = new StringBuilder(INSTRUCTION);
    prompt.append("\n最多输出 ").append(maxCandidates).append(" 条。\n\n## 对话\n");
    prompt.append(conversation == null ? "" : conversation);
    return prompt.toString();
  }

  /** 把模型返回的 JSON 数组解析为候选草案；解析失败返回空列表（不抛异常）。 */
  static List<ExtractedFact> parse(String response) {
    return ExtractionJsonParser.parse(response);
  }
}
