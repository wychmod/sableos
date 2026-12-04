package com.sableos.tool.interaction;

import com.fasterxml.jackson.databind.JsonNode;
import com.sableos.core.interaction.ResolvedTarget;
import com.sableos.core.interaction.TargetVersionResolver;
import java.util.Optional;
import java.util.Set;

/** HTTP 类工具的目标版本：URL + 方法 + 请求体参数哈希。 */
public final class HttpTargetVersionResolver implements TargetVersionResolver {

  private static final Set<String> TOOLS = Set.of("http_get", "http_post", "web_fetch");

  @Override
  public boolean supports(String toolName) {
    return TOOLS.contains(toolName);
  }

  @Override
  public Optional<ResolvedTarget> resolve(String toolName, String rawArgumentsJson) {
    JsonNode args = TargetResolverSupport.parse(rawArgumentsJson);
    String url = TargetResolverSupport.text(args, "url");
    if (url == null || url.isBlank()) {
      return Optional.empty();
    }
    String method = "http_post".equals(toolName) ? "POST" : "GET";
    String summary = method + " " + TargetResolverSupport.stripQuery(url);
    return Optional.of(
        new ResolvedTarget(
            toolName,
            url,
            url,
            "url:" + TargetResolverSupport.hash(method + "|" + url),
            TargetResolverSupport.paramsHash(toolName, rawArgumentsJson),
            summary,
            true));
  }
}
