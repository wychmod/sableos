package com.sableos.knowledge;

import com.sableos.core.knowledge.EmbeddingProvider;
import com.sableos.core.knowledge.EmbeddingVector;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 离线确定性嵌入桩：按 token / 字符 trigram 做特征哈希，并内置少量同义词归一。
 *
 * <p>不访问网络、不耗 token；用于 CI 与私有离线环境的双路召回验收。
 */
public final class MockEmbeddingProvider implements EmbeddingProvider {

  private static final Map<String, String> SYNONYMS = synonyms();
  private static final double ZERO_NORM_EPSILON = 1.0e-12d;
  private static final int MIN_DIMENSION = 4;
  private static final int TRIGRAM_LENGTH = 3;

  private final String name;
  private final String model;
  private final int dimension;

  public MockEmbeddingProvider(String name, String model, int dimension) {
    if (dimension < MIN_DIMENSION) {
      throw new IllegalArgumentException("mock embedding 维度必须 ≥ 4");
    }
    this.name = name == null || name.isBlank() ? "mock" : name.trim();
    this.model = model == null || model.isBlank() ? "mock-embedding" : model.trim();
    this.dimension = dimension;
  }

  public MockEmbeddingProvider() {
    this("mock", "mock-embedding", 64);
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
    float[] values = new float[dimension];
    String normalized = text == null ? "" : text.toLowerCase(Locale.ROOT);
    for (String token : tokens(normalized)) {
      if (token.isBlank()) {
        continue;
      }
      addFeature(values, canonical(token), 1.0f);
      for (int index = 0; index + TRIGRAM_LENGTH <= token.length(); index++) {
        addFeature(values, token.substring(index, index + TRIGRAM_LENGTH), 0.35f);
      }
    }
    normalize(values);
    return new EmbeddingVector(values);
  }

  /** 字符判定分词：避免 {@code \p{N}} 正则字面量触发 P3C/PMD 的 MessageFormat 解析缺陷。 */
  private static List<String> tokens(String value) {
    List<String> tokens = new java.util.ArrayList<>();
    StringBuilder word = new StringBuilder();
    for (int index = 0; index <= value.length(); index++) {
      boolean boundary = index == value.length() || !Character.isLetterOrDigit(value.charAt(index));
      if (boundary) {
        if (word.length() > 0) {
          tokens.add(word.toString());
          word.setLength(0);
        }
      } else {
        word.append(value.charAt(index));
      }
    }
    return tokens;
  }

  private static void addFeature(float[] values, String feature, float weight) {
    byte[] hash = digest(feature);
    int first = ((hash[0] & 0xff) << 8 | (hash[1] & 0xff)) % values.length;
    int second = ((hash[2] & 0xff) << 8 | (hash[3] & 0xff)) % values.length;
    float sign = (hash[4] & 1) == 0 ? 1.0f : -1.0f;
    values[first] += weight * sign;
    values[second] += weight * 0.5f;
  }

  private static void normalize(float[] values) {
    double norm = 0.0d;
    for (float value : values) {
      norm += value * value;
    }
    if (norm < ZERO_NORM_EPSILON) {
      values[0] = 1.0f;
      return;
    }
    float scale = (float) (1.0d / Math.sqrt(norm));
    for (int index = 0; index < values.length; index++) {
      values[index] *= scale;
    }
  }

  private static String canonical(String token) {
    String mapped = SYNONYMS.get(token);
    return mapped == null ? token : mapped;
  }

  private static byte[] digest(String value) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException("JVM 缺少 SHA-256", impossible);
    }
  }

  private static Map<String, String> synonyms() {
    Map<String, String> result = new HashMap<>(16);
    addGroup(result, "laptop", List.of("laptop", "notebook", "portable-computer", "笔记本", "便携电脑"));
    addGroup(result, "battery", List.of("battery", "runtime", "autonomy", "续航", "电池"));
    addGroup(result, "security", List.of("security", "compliance", "safety", "安全", "合规"));
    addGroup(result, "refund", List.of("refund", "reimbursement", "money-back", "退款", "报销"));
    addGroup(result, "leave", List.of("leave", "vacation", "holiday", "请假", "休假"));
    return Map.copyOf(result);
  }

  private static void addGroup(Map<String, String> target, String canonical, List<String> words) {
    for (String word : words) {
      target.put(word, canonical);
    }
  }
}
