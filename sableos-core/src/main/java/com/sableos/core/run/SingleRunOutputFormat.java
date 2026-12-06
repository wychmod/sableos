package com.sableos.core.run;

/** 单次运行的 stdout 输出模式。 */
public enum SingleRunOutputFormat {
  TEXT,
  JSON,
  JSONL;

  /**
   * 解析 CLI 字面量（大小写不敏感）。
   *
   * @param value 命令行取值
   * @return 合法模式；无法识别返回 null
   */
  public static SingleRunOutputFormat fromCli(String value) {
    if (value == null) {
      return TEXT;
    }
    if (value.isBlank()) {
      return null;
    }
    String candidate = value.trim();
    for (SingleRunOutputFormat format : values()) {
      if (asciiEqualsIgnoreCase(format.name(), candidate)) {
        return format;
      }
    }
    return null;
  }

  /** 仅对 ASCII 做大小写折叠，避免 Unicode 大小写映射引入意外的等值判定。 */
  private static boolean asciiEqualsIgnoreCase(String expected, String actual) {
    if (expected.length() != actual.length()) {
      return false;
    }
    for (int index = 0; index < expected.length(); index++) {
      if (asciiLower(expected.charAt(index)) != asciiLower(actual.charAt(index))) {
        return false;
      }
    }
    return true;
  }

  private static char asciiLower(char value) {
    return value >= 'A' && value <= 'Z' ? (char) (value + ('a' - 'A')) : value;
  }

  /** CLI 字面量。 */
  public String cliValue() {
    return name().toLowerCase(java.util.Locale.ROOT);
  }
}
