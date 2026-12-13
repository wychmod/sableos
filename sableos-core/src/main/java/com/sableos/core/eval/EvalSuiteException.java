package com.sableos.core.eval;

/** 题库结构不合规：解析期快速失败，消息点名文件与字段路径（059 FR-002）。 */
public class EvalSuiteException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /** 题库文件路径（为空时消息只带字段路径，供纯内存解析的用例使用）。 */
  private final String file;

  /** 出错的字段路径（如 {@code questions[2].expected.contains}）；不可定位时为空串。 */
  private final String field;

  public EvalSuiteException(String message) {
    this(null, null, message);
  }

  public EvalSuiteException(String file, String field, String message) {
    super(build(file, field, message));
    this.file = file == null ? "" : file;
    this.field = field == null ? "" : field;
  }

  public EvalSuiteException(String file, String field, String message, Throwable cause) {
    super(build(file, field, message), cause);
    this.file = file == null ? "" : file;
    this.field = field == null ? "" : field;
  }

  /** 题库文件路径；纯内存解析时为空串。 */
  public String file() {
    return file;
  }

  /** 出错字段路径；不可定位时为空串。 */
  public String field() {
    return field;
  }

  /** 一条带定位信息的消息：{@code <file> [<field>]: <message>}；缺项自动省略。 */
  private static String build(String file, String field, String message) {
    StringBuilder text = new StringBuilder();
    if (file != null && !file.isBlank()) {
      text.append(file.replaceAll("[\r\n]", "_"));
    }
    if (field != null && !field.isBlank()) {
      if (text.length() > 0) {
        text.append(' ');
      }
      text.append('[').append(field.replaceAll("[\r\n]", "_")).append(']');
    }
    if (text.length() > 0) {
      text.append(": ");
    }
    text.append(message == null ? "" : message.replaceAll("[\r\n]", "_"));
    return text.toString();
  }
}
