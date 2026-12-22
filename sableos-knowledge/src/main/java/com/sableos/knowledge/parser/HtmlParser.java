package com.sableos.knowledge.parser;

import com.sableos.core.knowledge.KnowledgeErrorCode;
import com.sableos.core.knowledge.KnowledgeException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

/** HTML 安全抽取：移除脚本 / 样式 / iframe / object / embed，再归一化为标题与段落文本。 */
public final class HtmlParser implements KnowledgeParser {

  @Override
  public DocumentKind kind() {
    return DocumentKind.HTML;
  }

  @Override
  public ParsedDocument parse(ValidatedDocument document) {
    String raw = new String(document.copyBytes(), StandardCharsets.UTF_8);
    Document html = Jsoup.parse(raw);
    html.select("script,style,noscript,iframe,object,embed,link,meta").remove();
    Element body = html.body();
    StringBuilder out = new StringBuilder(Math.min(raw.length(), 2_000_000));
    Elements nodes = body.select("h1,h2,h3,h4,h5,h6,p,li,pre,blockquote,td,th");
    for (Element node : nodes) {
      String text = node.text().trim();
      if (text.isEmpty()) {
        continue;
      }
      String tag = node.normalName();
      if (tag.startsWith("h") && tag.length() == 2 && Character.isDigit(tag.charAt(1))) {
        int level = Math.max(1, Math.min(6, tag.charAt(1) - '0'));
        out.append("#".repeat(level)).append(' ').append(text).append('\n');
      } else if ("li".equals(tag)) {
        out.append("- ").append(text).append('\n');
      } else if ("pre".equals(tag)) {
        out.append("```\n").append(node.wholeText().trim()).append("\n```\n");
      } else {
        out.append(text).append('\n');
      }
    }
    if (out.length() == 0) {
      out.append(body.text().trim());
    }
    if (out.length() == 0) {
      throw new KnowledgeException(KnowledgeErrorCode.DOCUMENT_REJECTED, "HTML 未抽取到正文");
    }
    String extractedTitle = html.title();
    String title = extractedTitle.isBlank() ? document.fileName() : extractedTitle.trim();
    return new ParsedDocument(title, DocumentKind.HTML.contentType(), out.toString(), List.of());
  }
}
