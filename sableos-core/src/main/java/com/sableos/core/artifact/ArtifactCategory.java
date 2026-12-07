package com.sableos.core.artifact;

/**
 * 受治理的临时产物类别（034 / 契约 §1）。
 *
 * <p>三类各自绑定一个受管存储根与一条保留期配置；未登记到本枚举的派生物不进入清理范围。
 */
public enum ArtifactCategory {

  /** 019 大工具结果的外置派生缓存。 */
  TOOL_RESULT_CACHE("tool-result-cache", "artifacts/tool-result-cache"),

  /** 025 写前快照（回退用）。 */
  TASK_SNAPSHOT("task-snapshot", "file-change-snapshots"),

  /** 030 试跑临时报告附件。 */
  PREFLIGHT_ARTIFACT("preflight-artifact", "artifacts/preflight");

  private final String configKey;
  private final String managedRelativeRoot;

  ArtifactCategory(String configKey, String managedRelativeRoot) {
    this.configKey = configKey;
    this.managedRelativeRoot = managedRelativeRoot;
  }

  /** 配置键后缀：{@code sableos.artifacts.retention.<configKey>}。 */
  public String configKey() {
    return configKey;
  }

  /** 相对工作区根的受管目录（不允许绝对路径，也不允许跳出工作区）。 */
  public String managedRelativeRoot() {
    return managedRelativeRoot;
  }

  /** 宽松解析：未知值返回 {@code null}，由调用方决定 400。 */
  public static ArtifactCategory parse(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    String normalized = asciiLower(value.trim());
    for (ArtifactCategory category : values()) {
      if (asciiLower(category.name()).equals(normalized) || category.configKey.equals(normalized)) {
        return category;
      }
    }
    return null;
  }

  /**
   * 逐字符 ASCII 小写（不用 {@code toLowerCase} / {@code equalsIgnoreCase}：Unicode 大小写映射会让 {@code
   * "tool-result-cache"} 之外的怪字符被误判为同一值，findsecbugs 也会报 {@code IMPROPER_UNICODE}）。
   */
  private static String asciiLower(String value) {
    StringBuilder lowered = new StringBuilder(value.length());
    for (int i = 0; i < value.length(); i++) {
      char current = value.charAt(i);
      lowered.append(current >= 'A' && current <= 'Z' ? (char) (current + ('a' - 'A')) : current);
    }
    return lowered.toString();
  }
}
