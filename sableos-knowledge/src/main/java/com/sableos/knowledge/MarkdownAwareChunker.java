package com.sableos.knowledge;

import com.sableos.core.knowledge.KnowledgeChunk;
import com.sableos.core.knowledge.KnowledgeDocument;
import com.sableos.core.knowledge.KnowledgeIds;
import com.sableos.knowledge.parser.PageBoundary;
import com.sableos.knowledge.parser.ParsedDocument;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 标题感知切分：字符窗口按行边界收敛，保留标题路径、chunk 序号与行/页区间。 */
public final class MarkdownAwareChunker {

  private static final String HEADING_MARKER = "#";

  private final int chunkSize;
  private final int chunkOverlap;

  public MarkdownAwareChunker(int chunkSize, int chunkOverlap) {
    if (chunkSize < 1) {
      throw new IllegalArgumentException("chunkSize 必须 ≥ 1");
    }
    if (chunkOverlap < 0 || chunkOverlap >= chunkSize) {
      throw new IllegalArgumentException("chunkOverlap 必须在 [0, chunkSize) 内");
    }
    this.chunkSize = chunkSize;
    this.chunkOverlap = chunkOverlap;
  }

  public MarkdownAwareChunker() {
    this(800, 120);
  }

  public int chunkSize() {
    return chunkSize;
  }

  public int chunkOverlap() {
    return chunkOverlap;
  }

  public List<KnowledgeChunk> chunk(
      String kbId, String generationId, KnowledgeDocument document, ParsedDocument parsed) {
    String text = parsed.text().replace("\r\n", "\n").replace('\r', '\n');
    if (text.isBlank()) {
      return List.of();
    }
    int[] lineStarts = lineStarts(text);
    List<HeadingMark> headings = headingMarks(text, lineStarts);
    List<KnowledgeChunk> result = new ArrayList<>();
    int step = Math.max(1, chunkSize - chunkOverlap);
    int start = 0;
    while (start < text.length()) {
      int targetEnd = Math.min(text.length(), start + chunkSize);
      int end = targetEnd;
      if (targetEnd < text.length()) {
        int newline = text.lastIndexOf('\n', targetEnd);
        if (newline > start + chunkSize / 2) {
          end = newline + 1;
        }
      }
      if (end <= start) {
        end = targetEnd;
      }
      String content = text.substring(start, end);
      if (!content.isBlank()) {
        int contentEndOffset = Math.max(start, end - 1);
        Integer startPage = pageAt(parsed.pageBoundaries(), start);
        Integer endPage = pageAt(parsed.pageBoundaries(), contentEndOffset);
        result.add(
            new KnowledgeChunk(
                KnowledgeIds.newChunkId(),
                kbId,
                generationId,
                document.id(),
                document.path(),
                document.title(),
                headingPathAt(headings, start),
                result.size(),
                lineAt(lineStarts, start),
                lineAt(lineStarts, contentEndOffset),
                startPage,
                endPage,
                content,
                estimateTokens(content),
                KnowledgeHash.sha256Hex(content)));
      }
      if (targetEnd >= text.length()) {
        break;
      }
      start += step;
    }
    return List.copyOf(result);
  }

  private static int[] lineStarts(String text) {
    List<Integer> starts = new ArrayList<>();
    starts.add(0);
    for (int index = 0; index < text.length(); index++) {
      if (text.charAt(index) == '\n' && index + 1 < text.length()) {
        starts.add(index + 1);
      }
    }
    int[] values = new int[starts.size()];
    for (int index = 0; index < starts.size(); index++) {
      values[index] = starts.get(index);
    }
    return values;
  }

  private static List<HeadingMark> headingMarks(String text, int[] lineStarts) {
    List<HeadingMark> marks = new ArrayList<>();
    for (int line = 0; line < lineStarts.length; line++) {
      int start = lineStarts[line];
      int end = line + 1 < lineStarts.length ? lineStarts[line + 1] : text.length();
      String value = text.substring(start, end).strip();
      if (!value.startsWith(HEADING_MARKER)) {
        continue;
      }
      int level = 0;
      while (level < value.length() && value.charAt(level) == HEADING_MARKER.charAt(0)) {
        level++;
      }
      if (level < 1
          || level > 6
          || level >= value.length()
          || !Character.isWhitespace(value.charAt(level))) {
        continue;
      }
      marks.add(new HeadingMark(start, level, value.substring(level).trim()));
    }
    return List.copyOf(marks);
  }

  private static String headingPathAt(List<HeadingMark> headings, int offset) {
    List<String> stack = new ArrayList<>();
    for (HeadingMark heading : headings) {
      if (heading.offset() > offset) {
        break;
      }
      while (stack.size() >= heading.level()) {
        stack.remove(stack.size() - 1);
      }
      stack.add(heading.text());
    }
    return String.join(" > ", stack);
  }

  private static int lineAt(int[] lineStarts, int offset) {
    int low = 0;
    int high = lineStarts.length - 1;
    while (low <= high) {
      int middle = (low + high) >>> 1;
      if (lineStarts[middle] <= offset) {
        low = middle + 1;
      } else {
        high = middle - 1;
      }
    }
    return Math.max(1, high + 1);
  }

  private static Integer pageAt(List<PageBoundary> boundaries, int offset) {
    if (boundaries == null || boundaries.isEmpty()) {
      return null;
    }
    Integer page = boundaries.get(0).pageNumber();
    for (PageBoundary boundary : boundaries) {
      if (boundary.startOffset() > offset) {
        break;
      }
      page = boundary.pageNumber();
    }
    return page;
  }

  private static int estimateTokens(String text) {
    return Math.max(1, (int) Math.ceil(text.codePointCount(0, text.length()) / 4.0d));
  }

  private record HeadingMark(int offset, int level, String text) {
    private HeadingMark {
      text =
          text == null || text.isBlank()
              ? "section-" + String.format(Locale.ROOT, "%d", level)
              : text;
    }
  }
}
