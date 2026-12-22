package com.sableos.knowledge.parser;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.knowledge.KnowledgeErrorCode;
import com.sableos.core.knowledge.KnowledgeException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collections;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** P1 解析器资源上限：CSV 输出放大与 JSON 流式节点/深度约束。 */
class KnowledgeParserLimitsTest {

  @Test
  @DisplayName("CSV 重复长表头导致输出超限时立即拒绝，不无限拼接")
  void csvRejectsHeaderAmplificationBeforeUnboundedOutput() {
    String header = "h".repeat(CsvParser.MAX_HEADER_CHARS);
    String headers = String.join(",", Collections.nCopies(CsvParser.MAX_COLUMNS, header));
    String row = String.join(",", Collections.nCopies(CsvParser.MAX_COLUMNS, "x"));
    StringBuilder csv = new StringBuilder(headers).append('\n');
    for (int index = 0; index < 80; index++) {
      csv.append(row).append('\n');
    }

    assertThatThrownBy(
            () ->
                new CsvParser().parse(document("amplified.csv", csv.toString(), DocumentKind.CSV)))
        .isInstanceOfSatisfying(
            KnowledgeException.class,
            error -> {
              assertThat(error.code()).isEqualTo(KnowledgeErrorCode.DOCUMENT_REJECTED);
              assertThat(error.getMessage()).contains("上限");
            });
  }

  @Test
  @DisplayName("CSV 单字段超限在字段缓冲区增长前拒绝")
  void csvRejectsOversizedField() {
    String csv = "header\n" + "x".repeat(CsvParser.MAX_FIELD_CHARS + 1);
    assertThatThrownBy(() -> new CsvParser().parse(document("field.csv", csv, DocumentKind.CSV)))
        .isInstanceOfSatisfying(
            KnowledgeException.class,
            error -> assertThat(error.code()).isEqualTo(KnowledgeErrorCode.DOCUMENT_REJECTED));
  }

  @Test
  @DisplayName("JSON 第 10,001 个节点在流式解析中拒绝")
  void jsonRejectsNodeOverflowDuringStreaming() {
    String json = "[" + String.join(",", Collections.nCopies(JsonParser.MAX_NODES, "0")) + "]";
    assertThatThrownBy(
            () -> new JsonParser().parse(document("nodes.json", json, DocumentKind.JSON)))
        .isInstanceOfSatisfying(
            KnowledgeException.class,
            error -> {
              assertThat(error.code()).isEqualTo(KnowledgeErrorCode.DOCUMENT_REJECTED);
              assertThat(error.getMessage()).contains("节点数");
            });
  }

  @Test
  @DisplayName("JSON 嵌套深度超限在流式解析中拒绝")
  void jsonRejectsExcessiveDepth() {
    String json = "[".repeat(JsonParser.MAX_DEPTH + 2) + "0" + "]".repeat(JsonParser.MAX_DEPTH + 2);
    assertThatThrownBy(() -> new JsonParser().parse(document("deep.json", json, DocumentKind.JSON)))
        .isInstanceOfSatisfying(
            KnowledgeException.class,
            error -> assertThat(error.code()).isEqualTo(KnowledgeErrorCode.DOCUMENT_REJECTED));
  }

  @Test
  @DisplayName("JSON 流式展平保留标题、数组下标与 null 语义")
  void jsonFlattenKeepsExistingShape() {
    ParsedDocument parsed =
        new JsonParser()
            .parse(document("ok.json", "{\"title\":\"T\",\"a\":[1,null]}", DocumentKind.JSON));

    assertThat(parsed.title()).isEqualTo("T");
    assertThat(parsed.text()).contains("$.a[0]: 1", "$.a[1]: null");
  }

  private static ValidatedDocument document(String name, String text, DocumentKind kind) {
    byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
    return new ValidatedDocument(Path.of(name), name, name, kind, bytes, "0".repeat(64));
  }
}
