package com.sableos.provider;

import com.alibaba.cloud.ai.dashscope.spec.DashScopeApiSpec;
import com.sableos.core.provider.Usage;
import java.util.Map;

/**
 * 上游原生用量 → 中立 {@link Usage} 的三态提取器（020 research D-05）。
 *
 * <p><b>防重复累计</b>：{@code promptTokens} / {@code completionTokens} / {@code totalTokens} 保持上游原口径；
 * {@code cacheReadTokens} / {@code cacheWriteTokens} 是 {@code promptTokens} 的分解子口径，绝不再相加。
 *
 * <p><b>三态</b>：正数为实测值，{@code 0} 为上游明确返回零，{@code null} 为上游未提供（不可用）。
 */
public final class UsageExtractor {

  private UsageExtractor() {}

  /**
   * 提取一次响应的使用量。
   *
   * @param usage Spring AI 用量包装（可为 null）
   * @return 三态用量；{@code usage == null} 时返回 null
   */
  public static Usage extract(org.springframework.ai.chat.metadata.Usage usage) {
    if (usage == null) {
      return null;
    }
    Object nativeUsage = usage.getNativeUsage();
    if (nativeUsage
        instanceof com.alibaba.cloud.ai.dashscope.spec.DashScopeApiSpec.TokenUsage token) {
      return fromDashScope(token);
    }
    if (nativeUsage instanceof org.springframework.ai.openai.api.OpenAiApi.Usage openAi) {
      return fromOpenAi(openAi);
    }
    if (nativeUsage instanceof Map<?, ?> map) {
      return fromMap(map, usage);
    }
    return new Usage(usage.getPromptTokens(), usage.getCompletionTokens(), usage.getTotalTokens());
  }

  private static Usage fromOpenAi(org.springframework.ai.openai.api.OpenAiApi.Usage nativeUsage) {
    Integer cachedRead =
        nativeUsage.promptTokensDetails() == null
            ? null
            : nativeUsage.promptTokensDetails().cachedTokens();
    return new Usage(
        nativeUsage.promptTokens(),
        nativeUsage.completionTokens(),
        nativeUsage.totalTokens(),
        cachedRead,
        null);
  }

  private static Usage fromDashScope(DashScopeApiSpec.TokenUsage nativeUsage) {
    Integer cachedRead = null;
    Integer cachedWrite = null;
    DashScopeApiSpec.PromptTokenDetailed detail = nativeUsage.promptTokenDetailed();
    if (detail != null) {
      cachedRead = detail.cachedTokens();
      if (detail.cacheCreationInputTokens() != null) {
        cachedWrite = detail.cacheCreationInputTokens();
      } else if (detail.cacheCreation() != null) {
        cachedWrite = detail.cacheCreation().ephemeral_5m_input_tokens();
      }
    }
    return new Usage(
        nativeUsage.inputTokens(),
        nativeUsage.outputTokens(),
        nativeUsage.totalTokens(),
        cachedRead,
        cachedWrite);
  }

  private static Usage fromMap(Map<?, ?> map, org.springframework.ai.chat.metadata.Usage fallback) {
    return new Usage(
        fallback.getPromptTokens(),
        fallback.getCompletionTokens(),
        fallback.getTotalTokens(),
        intOrNull(map, "cache_read_tokens", "cached_tokens", "cache_read_input_tokens"),
        intOrNull(map, "cache_write_tokens", "cache_creation_input_tokens"));
  }

  private static Integer intOrNull(Map<?, ?> map, String... keys) {
    for (String key : keys) {
      Object value = map.get(key);
      if (value instanceof Number number) {
        return number.intValue();
      }
      if (value instanceof Map<?, ?> nested) {
        Integer inner = intOrNull(nested, keys);
        if (inner != null) {
          return inner;
        }
      }
    }
    return null;
  }
}
