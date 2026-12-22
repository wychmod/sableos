package com.sableos.knowledge.parser;

import com.sableos.core.knowledge.KnowledgeErrorCode;
import com.sableos.core.knowledge.KnowledgeException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** RFC 4180 友好 CSV 解析：支持引号、转义双引号、逗号与换行，行/列/字段与输出总量均有硬上限。 */
public final class CsvParser implements KnowledgeParser {

  static final int MAX_ROWS = 10_000;
  static final int MAX_COLUMNS = 100;
  static final int MAX_FIELD_CHARS = 1024 * 1024;
  static final int MAX_HEADER_CHARS = 4096;
  static final int MAX_OUTPUT_CHARS = 24 * 1024 * 1024;

  @Override
  public DocumentKind kind() {
    return DocumentKind.CSV;
  }

  @Override
  public ParsedDocument parse(ValidatedDocument document) {
    String raw = new String(document.copyBytes(), StandardCharsets.UTF_8);
    StringBuilder out = new StringBuilder(Math.min(raw.length() + 64, MAX_OUTPUT_CHARS));
    out.append("# ").append(document.fileName()).append('\n');
    CsvRows rows = new CsvRows(out);
    List<String> row = new ArrayList<>();
    StringBuilder field = new StringBuilder();
    boolean quoted = false;
    for (int index = 0; index < raw.length(); index++) {
      char ch = raw.charAt(index);
      if (quoted) {
        if (ch == '"' && index + 1 < raw.length() && raw.charAt(index + 1) == '"') {
          appendFieldChar(field, '"');
          index++;
        } else if (ch == '"') {
          quoted = false;
        } else {
          appendFieldChar(field, ch);
        }
        continue;
      }
      if (ch == '"') {
        quoted = true;
      } else if (ch == ',') {
        addField(row, field);
      } else if (ch == '\r' || ch == '\n') {
        if (ch == '\r' && index + 1 < raw.length() && raw.charAt(index + 1) == '\n') {
          index++;
        }
        addField(row, field);
        rows.add(row);
        row = new ArrayList<>();
      } else {
        appendFieldChar(field, ch);
      }
    }
    if (field.length() > 0 || !row.isEmpty()) {
      addField(row, field);
      rows.add(row);
    }
    if (!rows.headerSeen) {
      throw new KnowledgeException(KnowledgeErrorCode.DOCUMENT_REJECTED, "CSV 没有数据行");
    }
    return new ParsedDocument(
        document.fileName(), DocumentKind.CSV.contentType(), out.toString(), List.of());
  }

  private static void addField(List<String> row, StringBuilder field) {
    if (row.size() >= MAX_COLUMNS) {
      throw new KnowledgeException(
          KnowledgeErrorCode.DOCUMENT_REJECTED, "CSV 列数超过上限 " + MAX_COLUMNS);
    }
    if (field.length() > MAX_FIELD_CHARS) {
      throw new KnowledgeException(
          KnowledgeErrorCode.DOCUMENT_REJECTED, "CSV 单个字段超过上限 " + MAX_FIELD_CHARS + " 字符");
    }
    row.add(field.toString().trim());
    field.setLength(0);
  }

  private static void appendFieldChar(StringBuilder field, char value) {
    if (field.length() >= MAX_FIELD_CHARS) {
      throw new KnowledgeException(
          KnowledgeErrorCode.DOCUMENT_REJECTED, "CSV 单个字段超过上限 " + MAX_FIELD_CHARS + " 字符");
    }
    field.append(value);
  }

  private static StringBuilder appendBounded(StringBuilder out, String value) {
    if (out.length() + (long) value.length() > MAX_OUTPUT_CHARS) {
      throw outputTooLarge();
    }
    return out.append(value);
  }

  private static void appendBounded(StringBuilder out, char value) {
    if (out.length() >= MAX_OUTPUT_CHARS) {
      throw outputTooLarge();
    }
    out.append(value);
  }

  private static KnowledgeException outputTooLarge() {
    return new KnowledgeException(
        KnowledgeErrorCode.DOCUMENT_REJECTED, "CSV 展开后超过上限 " + MAX_OUTPUT_CHARS + " 字符");
  }

  private static final class CsvRows {
    private final StringBuilder out;
    private List<String> headers;
    private boolean headerSeen;
    private int rows;
    private int dataRowIndex = 1;

    private CsvRows(StringBuilder out) {
      this.out = out;
    }

    private void add(List<String> row) {
      if (rows >= MAX_ROWS) {
        throw new KnowledgeException(
            KnowledgeErrorCode.DOCUMENT_REJECTED, "CSV 行数超过上限 " + MAX_ROWS);
      }
      rows++;
      if (!headerSeen) {
        headers = List.copyOf(row);
        headerSeen = true;
        validateHeaders(headers);
        return;
      }
      if (row.isEmpty()) {
        return;
      }
      appendBounded(out, "\n## row ");
      appendBounded(out, Integer.toString(dataRowIndex++));
      appendBounded(out, '\n');
      for (int column = 0; column < headers.size(); column++) {
        String value = column < row.size() ? row.get(column) : "";
        if (value.isBlank()) {
          continue;
        }
        appendBounded(out, "- ");
        appendBounded(out, headers.get(column));
        appendBounded(out, ": ");
        appendBounded(out, value);
        appendBounded(out, '\n');
      }
    }

    private static void validateHeaders(List<String> headers) {
      for (String header : headers) {
        if (header.length() > MAX_HEADER_CHARS) {
          throw new KnowledgeException(
              KnowledgeErrorCode.DOCUMENT_REJECTED, "CSV 表头字段超过上限 " + MAX_HEADER_CHARS + " 字符");
        }
      }
    }
  }
}
