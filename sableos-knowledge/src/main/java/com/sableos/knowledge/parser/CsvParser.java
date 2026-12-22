package com.sableos.knowledge.parser;

import com.sableos.core.knowledge.KnowledgeErrorCode;
import com.sableos.core.knowledge.KnowledgeException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** RFC 4180 友好 CSV 解析：支持引号、转义双引号、逗号与换行，行/列均有硬上限。 */
public final class CsvParser implements KnowledgeParser {

  private static final int MAX_ROWS = 10_000;
  private static final int MAX_COLUMNS = 100;

  @Override
  public DocumentKind kind() {
    return DocumentKind.CSV;
  }

  @Override
  public ParsedDocument parse(ValidatedDocument document) {
    String raw = new String(document.copyBytes(), StandardCharsets.UTF_8);
    List<List<String>> rows = readRows(raw);
    if (rows.isEmpty()) {
      throw new KnowledgeException(KnowledgeErrorCode.DOCUMENT_REJECTED, "CSV 没有数据行");
    }
    List<String> headers = rows.get(0);
    StringBuilder out = new StringBuilder(raw.length() + 64);
    out.append("# ").append(document.fileName()).append('\n');
    for (int rowIndex = 1; rowIndex < rows.size(); rowIndex++) {
      List<String> row = rows.get(rowIndex);
      out.append("\n## row ").append(rowIndex).append('\n');
      for (int column = 0; column < headers.size(); column++) {
        String value = column < row.size() ? row.get(column) : "";
        if (value.isBlank()) {
          continue;
        }
        out.append("- ").append(headers.get(column)).append(": ").append(value).append('\n');
      }
    }
    return new ParsedDocument(
        document.fileName(), DocumentKind.CSV.contentType(), out.toString(), List.of());
  }

  private static List<List<String>> readRows(String raw) {
    List<List<String>> rows = new ArrayList<>();
    List<String> row = new ArrayList<>();
    StringBuilder field = new StringBuilder();
    boolean quoted = false;
    for (int index = 0; index < raw.length(); index++) {
      char ch = raw.charAt(index);
      if (quoted) {
        if (ch == '"' && index + 1 < raw.length() && raw.charAt(index + 1) == '"') {
          field.append('"');
          index++;
        } else if (ch == '"') {
          quoted = false;
        } else {
          field.append(ch);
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
        addRow(rows, row);
        row = new ArrayList<>();
      } else {
        field.append(ch);
      }
    }
    if (field.length() > 0 || !row.isEmpty()) {
      addField(row, field);
      addRow(rows, row);
    }
    return List.copyOf(rows);
  }

  private static void addField(List<String> row, StringBuilder field) {
    if (row.size() >= MAX_COLUMNS) {
      throw new KnowledgeException(
          KnowledgeErrorCode.DOCUMENT_REJECTED, "CSV 列数超过上限 " + MAX_COLUMNS);
    }
    row.add(field.toString().trim());
    field.setLength(0);
  }

  private static void addRow(List<List<String>> rows, List<String> row) {
    if (rows.size() >= MAX_ROWS) {
      throw new KnowledgeException(KnowledgeErrorCode.DOCUMENT_REJECTED, "CSV 行数超过上限 " + MAX_ROWS);
    }
    if (!row.isEmpty()) {
      rows.add(List.copyOf(row));
    }
  }
}
