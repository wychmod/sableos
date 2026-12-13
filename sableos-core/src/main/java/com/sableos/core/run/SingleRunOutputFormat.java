package com.sableos.core.run;

/**
 * 单次运行的 stdout 输出模式。
 *
 * <p>033 的 {@link #TEXT} / {@link #JSON} / {@link #JSONL} 语义保持不变；056 新增显式选择的 {@link #JSON_V2} /
 * {@link #JSONL_V2}——旧格式的字段集合与顺序逐字节不变，新格式只在末尾追加 {@code outcome} 对象， 不存在「默认升级」。
 */
public enum SingleRunOutputFormat {
  TEXT("text", 1),
  JSON("json", 1),
  JSONL("jsonl", 1),
  JSON_V2("json2", 2),
  JSONL_V2("jsonl2", 2);

  private final String cliValue;
  private final int schemaVersion;

  SingleRunOutputFormat(String cliValue, int schemaVersion) {
    this.cliValue = cliValue;
    this.schemaVersion = schemaVersion;
  }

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
      if (asciiEqualsIgnoreCase(format.cliValue, candidate)) {
        return format;
      }
    }
    return null;
  }

  /** 是否为 056 的新版结果格式（{@code json2} / {@code jsonl2}）。 */
  public boolean isVersion2() {
    return schemaVersion >= 2;
  }

  /** 是否为 JSON 文档模式（{@code json} / {@code json2}，即非 JSONL 的结构化输出）。 */
  public boolean isJsonDocument() {
    return this == JSON || this == JSON_V2;
  }

  /** 是否为 JSON Lines 模式（{@code jsonl} / {@code jsonl2}）。 */
  public boolean isJsonLines() {
    return this == JSONL || this == JSONL_V2;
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
    return cliValue;
  }
}
