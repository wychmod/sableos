package com.sableos.knowledge.parser;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.sableos.core.knowledge.KnowledgeErrorCode;
import com.sableos.core.knowledge.KnowledgeException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** JSON 流式展平：节点数与嵌套深度在 token 解析过程中检查，不先物化整棵树。 */
public final class JsonParser implements KnowledgeParser {

  static final int MAX_NODES = 10_000;
  static final int MAX_DEPTH = 64;
  static final int MAX_STRING_CHARS = 20 * 1024 * 1024;

  private static final JsonFactory JSON_FACTORY =
      JsonFactory.builder()
          .streamReadConstraints(
              StreamReadConstraints.builder()
                  .maxNestingDepth(MAX_DEPTH)
                  .maxStringLength(MAX_STRING_CHARS)
                  .maxDocumentLength(24L * 1024L * 1024L)
                  .maxTokenCount((long) MAX_NODES * 4L)
                  .build())
          .build();

  @Override
  public DocumentKind kind() {
    return DocumentKind.JSON;
  }

  @Override
  public ParsedDocument parse(ValidatedDocument document) {
    String json = new String(document.copyBytes(), StandardCharsets.UTF_8);
    StringBuilder out = new StringBuilder();
    NodeCounter counter = new NodeCounter();
    String[] title = new String[] {document.fileName()};
    try (com.fasterxml.jackson.core.JsonParser parser = JSON_FACTORY.createParser(json)) {
      JsonToken first = parser.nextToken();
      if (first == null) {
        throw new KnowledgeException(KnowledgeErrorCode.DOCUMENT_REJECTED, "JSON 为空");
      }
      flatten(parser, "$", 0, true, counter, out, title);
      if (parser.nextToken() != null) {
        throw new KnowledgeException(KnowledgeErrorCode.DOCUMENT_REJECTED, "JSON 只能包含一个根值");
      }
    } catch (KnowledgeException rejected) {
      throw rejected;
    } catch (IOException error) {
      throw new KnowledgeException(KnowledgeErrorCode.DOCUMENT_REJECTED, "JSON 解析失败", false, error);
    }
    return new ParsedDocument(title[0], DocumentKind.JSON.contentType(), out.toString(), List.of());
  }

  private static void flatten(
      com.fasterxml.jackson.core.JsonParser parser,
      String path,
      int depth,
      boolean root,
      NodeCounter counter,
      StringBuilder out,
      String[] title)
      throws IOException {
    if (depth > MAX_DEPTH) {
      throw new KnowledgeException(KnowledgeErrorCode.DOCUMENT_REJECTED, "JSON 嵌套超过上限");
    }
    counter.accept();
    JsonToken token = parser.currentToken();
    if (token == JsonToken.START_OBJECT) {
      while (parser.nextToken() != JsonToken.END_OBJECT) {
        String fieldName = parser.currentName();
        JsonToken valueToken = parser.nextToken();
        if (root
            && "title".equals(fieldName)
            && valueToken != null
            && valueToken.isScalarValue()
            && valueToken != JsonToken.VALUE_NULL) {
          title[0] = parser.getText();
        }
        flatten(parser, path + "." + fieldName, depth + 1, false, counter, out, title);
      }
      return;
    }
    if (token == JsonToken.START_ARRAY) {
      int index = 0;
      while (parser.nextToken() != JsonToken.END_ARRAY) {
        flatten(parser, path + "[" + index++ + "]", depth + 1, false, counter, out, title);
      }
      return;
    }
    if (token == JsonToken.VALUE_NULL) {
      out.append("- ").append(path).append(": null\n");
      return;
    }
    out.append("- ").append(path).append(": ").append(parser.getText()).append('\n');
  }

  private static final class NodeCounter {
    private int nodes;

    private void accept() {
      nodes++;
      if (nodes > MAX_NODES) {
        throw new KnowledgeException(KnowledgeErrorCode.DOCUMENT_REJECTED, "JSON 节点数超过上限");
      }
    }
  }
}
