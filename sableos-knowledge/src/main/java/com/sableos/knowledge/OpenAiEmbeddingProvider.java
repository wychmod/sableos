package com.sableos.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sableos.core.knowledge.EmbeddingProvider;
import com.sableos.core.knowledge.EmbeddingVector;
import com.sableos.core.knowledge.KnowledgeErrorCode;
import com.sableos.core.knowledge.KnowledgeException;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** OpenAI 兼容 {@code /embeddings} 客户端；DashScope compatible-mode 也走同一协议。 */
public final class OpenAiEmbeddingProvider implements EmbeddingProvider {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String DEFAULT_OPENAI_BASE_URL = "https://api.openai.com/v1";
  private static final String DEFAULT_DASHSCOPE_BASE_URL =
      "https://dashscope.aliyuncs.com/compatible-mode/v1";
  private static final int HTTP_OK_MIN = 200;
  private static final int HTTP_OK_MAX = 300;
  private static final String PATH_SEPARATOR = "/";

  private final String name;
  private final String model;
  private final String apiKey;
  private final URI endpoint;
  private final Duration timeout;
  private final HttpClient client;
  private volatile int dimension;

  public OpenAiEmbeddingProvider(EmbeddingProviderDefinition definition) {
    this.name = definition.name();
    this.model = definition.model();
    this.apiKey = definition.apiKey();
    this.dimension = definition.dimension();
    this.timeout = definition.timeout();
    String base = definition.baseUrl();
    if (base == null || base.isBlank()) {
      base =
          "dashscope".equals(definition.providerType())
              ? DEFAULT_DASHSCOPE_BASE_URL
              : DEFAULT_OPENAI_BASE_URL;
    }
    this.endpoint = URI.create(stripTrailingSlash(base) + PATH_SEPARATOR + "embeddings");
    this.client = HttpClient.newBuilder().connectTimeout(timeout).build();
  }

  @Override
  public String name() {
    return name;
  }

  @Override
  public String model() {
    return model;
  }

  @Override
  public int dimension() {
    return dimension;
  }

  @Override
  public EmbeddingVector embed(String text) {
    ObjectNode body = MAPPER.createObjectNode();
    body.put("model", model);
    body.put("input", text == null ? "" : text);
    HttpRequest.Builder request =
        HttpRequest.newBuilder(endpoint)
            .timeout(timeout)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString()));
    if (apiKey != null && !apiKey.isBlank()) {
      request.header("Authorization", "Bearer " + apiKey);
    }
    try {
      HttpResponse<String> response =
          client.send(request.build(), HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() < HTTP_OK_MIN || response.statusCode() >= HTTP_OK_MAX) {
        throw new KnowledgeException(
            KnowledgeErrorCode.EMBEDDING_UNAVAILABLE,
            "embedding 服务返回 HTTP " + response.statusCode(),
            true);
      }
      JsonNode root = MAPPER.readTree(response.body());
      JsonNode data = root.path("data");
      if (!data.isArray() || data.isEmpty()) {
        throw new KnowledgeException(
            KnowledgeErrorCode.EMBEDDING_UNAVAILABLE, "embedding 响应缺少 data", true);
      }
      JsonNode embedding = data.get(0).path("embedding");
      if (!embedding.isArray() || embedding.isEmpty()) {
        throw new KnowledgeException(
            KnowledgeErrorCode.EMBEDDING_UNAVAILABLE, "embedding 响应缺少向量", true);
      }
      float[] values = new float[embedding.size()];
      for (int index = 0; index < embedding.size(); index++) {
        values[index] = (float) embedding.get(index).asDouble();
      }
      EmbeddingVector vector = new EmbeddingVector(values);
      if (dimension > 0 && vector.dimension() != dimension) {
        throw new KnowledgeException(
            KnowledgeErrorCode.EMBEDDING_DIMENSION_MISMATCH,
            "embedding 返回维度 "
                + vector.dimension()
                + " 与配置维度 "
                + dimension
                + " 不一致；需全量重建新 STAGING 代",
            false);
      }
      if (dimension == 0) {
        dimension = vector.dimension();
      }
      return vector;
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new KnowledgeException(
          KnowledgeErrorCode.EMBEDDING_UNAVAILABLE, "embedding 请求被中断", true, interrupted);
    } catch (IOException error) {
      throw new KnowledgeException(
          KnowledgeErrorCode.EMBEDDING_UNAVAILABLE,
          "embedding 请求失败：" + safe(error.getMessage()),
          true,
          error);
    }
  }

  private static String stripTrailingSlash(String value) {
    String result = value.trim();
    while (result.endsWith(PATH_SEPARATOR)) {
      result = result.substring(0, result.length() - 1);
    }
    return result;
  }

  private static String safe(String value) {
    return value == null ? "unknown" : value.replaceAll("[\r\n]", "_");
  }
}
