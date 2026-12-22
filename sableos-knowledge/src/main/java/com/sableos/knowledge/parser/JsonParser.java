package com.sableos.knowledge.parser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.knowledge.KnowledgeErrorCode;
import com.sableos.core.knowledge.KnowledgeException;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/** JSON 展平解析：限制节点数与深度，数组元素按确定性下标输出。 */
public final class JsonParser implements KnowledgeParser {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final int MAX_NODES = 10_000;
  private static final int MAX_DEPTH = 64;

  @Override
  public DocumentKind kind() {
    return DocumentKind.JSON;
  }

  @Override
  public ParsedDocument parse(ValidatedDocument document) {
    JsonNode root;
    try {
      root = MAPPER.readTree(new String(document.copyBytes(), StandardCharsets.UTF_8));
    } catch (Exception error) {
      throw new KnowledgeException(KnowledgeErrorCode.DOCUMENT_REJECTED, "JSON 解析失败", false, error);
    }
    if (root == null || root.isMissingNode()) {
      throw new KnowledgeException(KnowledgeErrorCode.DOCUMENT_REJECTED, "JSON 为空");
    }
    StringBuilder out = new StringBuilder();
    int[] counter = new int[] {0};
    flatten(root, "$", 0, counter, out);
    String title =
        root.isObject() && root.has("title") && root.get("title").isValueNode()
            ? root.get("title").asText()
            : document.fileName();
    return new ParsedDocument(title, DocumentKind.JSON.contentType(), out.toString(), List.of());
  }

  private static void flatten(
      JsonNode node, String path, int depth, int[] counter, StringBuilder out) {
    if (depth > MAX_DEPTH) {
      throw new KnowledgeException(KnowledgeErrorCode.DOCUMENT_REJECTED, "JSON 嵌套超过上限");
    }
    counter[0]++;
    if (counter[0] > MAX_NODES) {
      throw new KnowledgeException(KnowledgeErrorCode.DOCUMENT_REJECTED, "JSON 节点数超过上限");
    }
    if (node == null || node.isNull()) {
      out.append("- ").append(path).append(": null\n");
      return;
    }
    if (node.isObject()) {
      Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
      while (fields.hasNext()) {
        Map.Entry<String, JsonNode> field = fields.next();
        flatten(field.getValue(), path + "." + field.getKey(), depth + 1, counter, out);
      }
      return;
    }
    if (node.isArray()) {
      for (int index = 0; index < node.size(); index++) {
        flatten(node.get(index), path + "[" + index + "]", depth + 1, counter, out);
      }
      return;
    }
    out.append("- ").append(path).append(": ").append(node.asText()).append('\n');
  }
}
