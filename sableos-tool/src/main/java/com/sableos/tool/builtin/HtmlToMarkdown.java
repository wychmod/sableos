package com.sableos.tool.builtin;

import com.sableos.tool.ToolFailureException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Set;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;

/**
 * 把 HTML 收成模型能读的 Markdown：保留标题、段落、列表、链接和代码块，去掉 script / style / nav / footer / iframe。
 *
 * <p>编码由调用方决定：传入的 charset 优先（来自 Content-Type）；传 null 时 jsoup 按 meta 探测，再不行用 UTF-8。
 */
final class HtmlToMarkdown {

  private static final int MAX_DEPTH = 64;

  private static final int HEADING_TAG_LENGTH = 2;

  private static final char HEADING_MARK = 'h';

  /** 下标 + 1 即标题级别：{@code h1} → 1。 */
  private static final String HEADING_LEVELS = "123456";

  private static final String TAG_UL = "ul";

  private static final String TAG_OL = "ol";

  private static final String TAG_LI = "li";

  private static final Set<String> SKIPPED = Set.of("script", "style", "nav", "footer", "iframe");

  /**
   * 块级标签：在 {@link #appendMixed} 里按块处理；其余（a/code/br/span/strong…）按行内渲染， 否则 div/td 里直接出现的链接会只剩文字、丢掉
   * href。
   */
  private static final Set<String> BLOCK_TAGS =
      Set.of(
          "address",
          "article",
          "aside",
          "blockquote",
          "body",
          "dd",
          "details",
          "div",
          "dl",
          "dt",
          "fieldset",
          "figcaption",
          "figure",
          "form",
          "h1",
          "h2",
          "h3",
          "h4",
          "h5",
          "h6",
          "header",
          "hr",
          "html",
          "li",
          "main",
          "nav",
          "ol",
          "p",
          "pre",
          "section",
          "table",
          "tbody",
          "td",
          "tfoot",
          "th",
          "thead",
          "tr",
          "ul");

  private HtmlToMarkdown() {}

  static String convert(byte[] html, String charsetName, String baseUri) {
    Document document;
    try {
      document = Jsoup.parse(new ByteArrayInputStream(html), charsetName, baseUri);
    } catch (IOException | RuntimeException ex) {
      throw new ToolFailureException("HTML 解析失败", false);
    }
    document.select("script, style, nav, footer, iframe").remove();
    StringBuilder out = new StringBuilder();
    String title = normalize(document.title());
    if (!title.isEmpty()) {
      out.append("# ").append(title).append("\n\n");
    }
    if (document.body() != null) {
      appendElement(document.body(), out, 0);
    }
    return out.toString().strip();
  }

  private static void appendElement(Element element, StringBuilder out, int depth) {
    if (depth > MAX_DEPTH) {
      String text = normalize(element.text());
      if (!text.isEmpty()) {
        out.append(text).append("\n\n");
      }
      return;
    }
    String tag = element.normalName();
    if (SKIPPED.contains(tag)) {
      return;
    }
    int heading = headingLevel(tag);
    if (heading > 0) {
      appendHeading(element, out, heading);
      return;
    }
    switch (tag) {
      case "p":
        appendParagraph(element, out);
        return;
      case "ul":
        appendList(element, out, false, 0);
        return;
      case "ol":
        appendList(element, out, true, 0);
        return;
      case "pre":
        appendCode(element, out);
        return;
      default:
        appendMixed(element, out, depth);
    }
  }

  private static int headingLevel(String tag) {
    if (tag.length() != HEADING_TAG_LENGTH || tag.charAt(0) != HEADING_MARK) {
      return 0;
    }
    int index = HEADING_LEVELS.indexOf(tag.charAt(1));
    if (index < 0) {
      return 0;
    }
    return index + 1;
  }

  private static void appendHeading(Element element, StringBuilder out, int level) {
    String text = inline(element);
    if (text.isEmpty()) {
      return;
    }
    out.append("#".repeat(level)).append(' ').append(text).append("\n\n");
  }

  private static void appendParagraph(Element element, StringBuilder out) {
    String text = inline(element);
    if (text.isEmpty()) {
      return;
    }
    out.append(text).append("\n\n");
  }

  private static void appendCode(Element element, StringBuilder out) {
    String code = element.wholeText().replace("\r\n", "\n").replace('\r', '\n').strip();
    if (code.isEmpty()) {
      return;
    }
    out.append("```\n").append(code).append("\n```\n\n");
  }

  private static void appendList(Element list, StringBuilder out, boolean ordered, int nesting) {
    int index = 1;
    boolean any = false;
    String indent = "  ".repeat(Math.max(0, nesting));
    for (Element child : list.children()) {
      if (!TAG_LI.equals(child.normalName())) {
        continue;
      }
      any = true;
      out.append(indent).append(ordered ? index + ". " : "- ");
      out.append(itemText(child)).append('\n');
      for (Element nested : child.children()) {
        String name = nested.normalName();
        if (isListTag(name)) {
          appendList(nested, out, TAG_OL.equals(name), nesting + 1);
        }
      }
      index++;
    }
    // 只有顶层列表末尾补空行；嵌套列表补空行会把父列表从中间截断。
    if (any && nesting == 0) {
      out.append('\n');
    }
  }

  private static void appendMixed(Element element, StringBuilder out, int depth) {
    StringBuilder loose = new StringBuilder();
    for (Node child : element.childNodes()) {
      if (child instanceof Element nested) {
        if (isBlockTag(nested.normalName())) {
          flushLoose(loose, out);
          appendElement(nested, out, depth + 1);
        } else {
          appendInlineNode(nested, loose, true);
        }
      } else if (child instanceof TextNode textNode) {
        loose.append(textNode.getWholeText());
      }
    }
    flushLoose(loose, out);
  }

  private static boolean isBlockTag(String tag) {
    return BLOCK_TAGS.contains(tag);
  }

  private static void flushLoose(StringBuilder loose, StringBuilder out) {
    String text = normalize(loose.toString());
    loose.setLength(0);
    if (!text.isEmpty()) {
      out.append(text).append("\n\n");
    }
  }

  private static String inline(Element element) {
    StringBuilder out = new StringBuilder();
    appendInline(element, out, true);
    return normalize(out.toString());
  }

  private static String itemText(Element item) {
    StringBuilder out = new StringBuilder();
    appendInline(item, out, false);
    return normalize(out.toString());
  }

  private static void appendInline(Element element, StringBuilder out, boolean includeLists) {
    for (Node child : element.childNodes()) {
      appendInlineNode(child, out, includeLists);
    }
  }

  private static void appendInlineNode(Node node, StringBuilder out, boolean includeLists) {
    if (node instanceof TextNode textNode) {
      out.append(textNode.getWholeText());
      return;
    }
    if (!(node instanceof Element element)) {
      return;
    }
    String tag = element.normalName();
    if (SKIPPED.contains(tag)) {
      return;
    }
    if (skipNestedList(includeLists, tag)) {
      return;
    }
    switch (tag) {
      case "br":
        out.append('\n');
        return;
      case "a":
        appendLink(element, out);
        return;
      case "code":
        out.append('`').append(element.text()).append('`');
        return;
      default:
        appendInline(element, out, includeLists);
    }
  }

  private static boolean isListTag(String tag) {
    if (TAG_UL.equals(tag)) {
      return true;
    }
    return TAG_OL.equals(tag);
  }

  private static boolean skipNestedList(boolean includeLists, String tag) {
    if (includeLists) {
      return false;
    }
    return isListTag(tag);
  }

  private static void appendLink(Element element, StringBuilder out) {
    String label = normalize(element.text());
    String href = element.absUrl("href");
    if (href.isEmpty()) {
      href = element.attr("href").trim();
    }
    if (href.isEmpty()) {
      out.append(label);
      return;
    }
    if (label.isEmpty()) {
      label = href;
    }
    out.append('[').append(label).append("](").append(href).append(')');
  }

  private static String normalize(String value) {
    StringBuilder out = new StringBuilder(value.length());
    boolean pendingSpace = false;
    for (int i = 0; i < value.length(); i++) {
      char ch = value.charAt(i);
      if (ch == '\n' || ch == '\r') {
        pendingSpace = false;
        out.append('\n');
        continue;
      }
      if (Character.isWhitespace(ch)) {
        pendingSpace = true;
        continue;
      }
      if (pendingSpace && out.length() > 0 && out.charAt(out.length() - 1) != '\n') {
        out.append(' ');
      }
      pendingSpace = false;
      out.append(ch);
    }
    return strip(out);
  }

  private static String strip(StringBuilder value) {
    int start = 0;
    int end = value.length();
    while (start < end && Character.isWhitespace(value.charAt(start))) {
      start++;
    }
    while (end > start && Character.isWhitespace(value.charAt(end - 1))) {
      end--;
    }
    return value.substring(start, end);
  }
}
