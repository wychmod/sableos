package com.sableos.core.filechange;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * {@code read_file} 结果的版本元信息编解码（044）。
 *
 * <p><b>为什么放在返回文本里而不是会话消息字段</b>：{@code sessions.messages_json} 是 020 的持久化契约，旧会话反序列化 不能被破坏（{@code
 * LegacySessionDeserializationTest}）。在工具返回文本尾部追加一段固定格式注释，是唯一<b>不改持久化契约</b>的 实现；{@code
 * PromptBuilder} 在送模型前解析并<b>剥离</b>它，{@code sessions.messages_json} 与 {@code
 * tool_invocations.result_json} 仍保留完整原文（含元信息）。
 *
 * <p><b>为什么不用 JSON</b>：{@code @Tool} 管道的 String 返回值会被外层再 JSON 序列化一次（{@code AnnotatedToolAdapter}），
 * 双引号与反斜杠在会话正文里变成 {@code \"} / {@code \\}，按 JSON 解析会连环转义。这里改用<b>只用安全字符</b>的 {@code key=value}
 * 形式（值统一百分号编码），无论处于原文还是 JSON 编码态，标记文本本身都不变形，解析与剥离只需 普通字符串索引。
 *
 * <p>格式：{@code \n<!-- sableos:read path=<enc> realPath=<enc> lines=<s>-<e> sha=<hex> size=<n>
 * at=<iso> call=<enc> -->}。 与 027 的 {@code <!-- sableos:mem ... -->} 同一家族但独立前缀，互不干扰。
 *
 * <p><b>解析失败绝不剥离</b>（与 027 的纪律一致）：标记存在但字段不可解析时按普通正文对待，避免静默吞掉文件内容。
 */
public final class ReadFileVersionTag {

  /** 元信息标记前缀（不含换行；解析时按最后出现位置定位）。 */
  public static final String MARKER = "<!-- sableos:read ";

  /** 元信息标记后缀。 */
  public static final String TERMINATOR = " -->";

  private static final String FIELD_PATH = "path";
  private static final String FIELD_REAL_PATH = "realPath";
  private static final String FIELD_LINES = "lines";
  private static final String FIELD_SHA = "sha";
  private static final String FIELD_SIZE = "size";
  private static final String FIELD_READ_AT = "at";
  private static final String FIELD_TOOL_CALL_ID = "call";

  private static final char FIELD_SEPARATOR = ' ';
  private static final char KEY_VALUE_SEPARATOR = '=';
  private static final char LINE_RANGE_SEPARATOR = '-';

  /** 空值占位（百分号编码后不会有歧义：{@code -} 是保留字符，编码值只可能是 {@code -} 本身）。 */
  private static final String ABSENT_VALUE = "-";

  /** JSON 字符串编码态的换行转义序列长度与字符（用于剥离前导换行）。 */
  private static final int JSON_ESCAPE_LENGTH = 2;

  /** 反斜杠字符（外层 JSON 编码态里换行会被写成 {@code \n} 两个字符）。 */
  private static final char BACKSLASH = '\\';

  /** 小写 {@code n}：与 {@link #BACKSLASH} 一起识别 JSON 转义换行。 */
  private static final char LETTER_N = 'n';

  /** 换行字符（纯文本态的标记前导符）。 */
  private static final char NEWLINE = '\n';

  /** 元信息字段数上限（7 个字段），用于 HashMap 初始容量。 */
  private static final int INITIAL_CAPACITY = 16;

  private ReadFileVersionTag() {}

  /**
   * 在结果文本尾部追加元信息。
   *
   * @param content 工具原本要返回的正文
   * @param record 本次读取的版本记录
   * @return 带元信息的文本；任一参数为空时原样返回
   */
  public static String append(String content, ReadVersionRecord record) {
    if (content == null || record == null) {
      return content;
    }
    StringBuilder body = new StringBuilder(MARKER);
    appendField(body, FIELD_PATH, record.path());
    appendField(body, FIELD_REAL_PATH, record.realPath());
    appendField(body, FIELD_LINES, record.startLine() + "-" + record.endLine());
    appendField(body, FIELD_SHA, record.sha256());
    appendField(body, FIELD_SIZE, String.valueOf(record.sizeBytes()));
    appendField(body, FIELD_READ_AT, record.readAt() == null ? null : record.readAt().toString());
    appendField(body, FIELD_TOOL_CALL_ID, record.toolCallId());
    body.append(TERMINATOR);
    return content + "\n" + body;
  }

  private static void appendField(StringBuilder out, String key, String value) {
    if (out.length() > MARKER.length()) {
      out.append(FIELD_SEPARATOR);
    }
    out.append(key).append(KEY_VALUE_SEPARATOR).append(encode(value));
  }

  /**
   * 解析尾部元信息。
   *
   * @param content 工具结果原文（可为纯文本，也可为外层 JSON 字符串编码态）
   * @return 命中且字段可解析时返回「剥离后的正文 + 版本记录」；否则空
   */
  public static Optional<Parsed> parse(String content) {
    if (content == null) {
      return Optional.empty();
    }
    int markerStart = content.lastIndexOf(MARKER);
    if (markerStart < 0) {
      return Optional.empty();
    }
    int terminator = content.indexOf(TERMINATOR, markerStart + MARKER.length());
    if (terminator < 0) {
      return Optional.empty();
    }
    Map<String, String> fields =
        fieldsOf(content.substring(markerStart + MARKER.length(), terminator));
    String realPath = fields.get(FIELD_REAL_PATH);
    if (realPath == null || realPath.isBlank()) {
      return Optional.empty();
    }
    String sha = fields.get(FIELD_SHA);
    ReadVersionRecord record =
        new ReadVersionRecord(
            fields.get(FIELD_PATH),
            realPath,
            linePart(fields.get(FIELD_LINES), 0),
            linePart(fields.get(FIELD_LINES), 1),
            sha == null || sha.isBlank() ? null : sha,
            sizeOf(fields.get(FIELD_SIZE)),
            instantOf(fields.get(FIELD_READ_AT)),
            fields.get(FIELD_TOOL_CALL_ID));
    return Optional.of(new Parsed(stripPrefix(content, markerStart, terminator), record));
  }

  /** 仅在能成功解析时剥离元信息；否则原样返回（绝不因为元信息损坏而丢正文）。 */
  public static String strip(String content) {
    return parse(content).map(Parsed::strippedContent).orElse(content);
  }

  private static Map<String, String> fieldsOf(String body) {
    Map<String, String> fields = new HashMap<>(INITIAL_CAPACITY);
    for (String token : body.split(String.valueOf(FIELD_SEPARATOR))) {
      int separator = token.indexOf(KEY_VALUE_SEPARATOR);
      if (separator <= 0) {
        continue;
      }
      fields.put(token.substring(0, separator), decode(token.substring(separator + 1)));
    }
    return fields;
  }

  /** 去掉「标记 + 其前一个换行」；兼容纯文本换行与外层 JSON 编码态的 {@code \n}。 */
  private static String stripPrefix(String content, int markerStart, int terminator) {
    int cutFrom = markerStart;
    if (cutFrom >= JSON_ESCAPE_LENGTH
        && content.charAt(cutFrom - JSON_ESCAPE_LENGTH) == BACKSLASH
        && content.charAt(cutFrom - 1) == LETTER_N) {
      cutFrom -= JSON_ESCAPE_LENGTH;
    } else if (cutFrom >= 1 && content.charAt(cutFrom - 1) == NEWLINE) {
      cutFrom -= 1;
    }
    int cutTo = terminator + TERMINATOR.length();
    return content.substring(0, cutFrom) + content.substring(cutTo);
  }

  private static int linePart(String range, int index) {
    if (range == null) {
      return 0;
    }
    int separator = range.indexOf(LINE_RANGE_SEPARATOR);
    String part =
        index == 0
            ? (separator < 0 ? range : range.substring(0, separator))
            : (separator < 0 ? "" : range.substring(separator + 1));
    try {
      return Integer.parseInt(part.trim());
    } catch (NumberFormatException malformed) {
      return 0;
    }
  }

  private static long sizeOf(String value) {
    try {
      return value == null ? -1L : Long.parseLong(value);
    } catch (NumberFormatException malformed) {
      return -1L;
    }
  }

  private static Instant instantOf(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    try {
      return Instant.parse(value);
    } catch (DateTimeParseException malformed) {
      return null;
    }
  }

  /** 百分号编码：只保留 {@code A-Z a-z 0-9 - . _ ~}，其余按 UTF-8 字节转 {@code %XX}。 */
  static String encode(String value) {
    if (value == null) {
      return ABSENT_VALUE;
    }
    StringBuilder out = new StringBuilder(value.length());
    for (byte raw : value.getBytes(StandardCharsets.UTF_8)) {
      int current = raw & 0xFF;
      if (isUnreserved(current)) {
        out.append((char) current);
      } else {
        out.append('%')
            .append(Character.toUpperCase(Character.forDigit(current >> 4, 16)))
            .append(Character.toUpperCase(Character.forDigit(current & 0xF, 16)));
      }
    }
    return out.toString();
  }

  /** 百分号解码；非法转义按原文保留，绝不抛异常。 */
  static String decode(String value) {
    if (value == null || ABSENT_VALUE.equals(value)) {
      return null;
    }
    ByteArrayOutputStream bytes = new ByteArrayOutputStream(value.length());
    for (int index = 0; index < value.length(); index++) {
      char current = value.charAt(index);
      if (current == '%' && index + 2 < value.length()) {
        int high = Character.digit(value.charAt(index + 1), 16);
        int low = Character.digit(value.charAt(index + 2), 16);
        if (high >= 0 && low >= 0) {
          bytes.write((high << 4) | low);
          index += 2;
          continue;
        }
      }
      byte[] raw = String.valueOf(current).getBytes(StandardCharsets.UTF_8);
      bytes.write(raw, 0, raw.length);
    }
    return bytes.toString(StandardCharsets.UTF_8);
  }

  private static boolean isUnreserved(int current) {
    return (current >= 'A' && current <= 'Z')
        || (current >= 'a' && current <= 'z')
        || (current >= '0' && current <= '9')
        || current == '-'
        || current == '.'
        || current == '_'
        || current == '~';
  }

  /** 解析结果：模型可见正文（已剥离元信息）+ 版本记录。 */
  public record Parsed(String strippedContent, ReadVersionRecord record) {}
}
