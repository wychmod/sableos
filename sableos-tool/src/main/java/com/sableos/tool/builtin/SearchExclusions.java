package com.sableos.tool.builtin;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * {@code grep} / {@code glob} 共用的目录排除规则（037 US4）。
 *
 * <p><b>匹配语义</b>：配置项 {@code sableos.tools.search.exclude} 的每一项是一条以 {@code /} 分隔的相对路径段序列 （如 {@code
 * node_modules}、{@code build/generated}）。一个<b>目录</b>相对搜索根的路径以某条规则<b>结尾</b>时即命中： {@code
 * node_modules} 命中任意层级下的同名目录，{@code build/generated} 只命中这两级连在一起的情形。规则不是 glob， 不支持通配符，{@code *}
 * 按普通字符处理；逐段比较<b>大小写不敏感</b>（Windows / macOS 文件系统本就不敏感，Linux 上写小写即可）。
 *
 * <p>规则空 = 不排除任何目录，{@code grep} / {@code glob} 的行为与 037 之前逐字节一致（FR-010）。规则只作用于目录、 且由 {@link
 * FileTools} 在 {@code preVisitDirectory} 里用 {@code SKIP_SUBTREE} 生效——被排除的子树<b>不会被遍历</b>，
 * 不是先走完再过滤（FR-009）。
 */
public final class SearchExclusions {

  /** 不排除任何目录；两个搜索工具缺省都用它，保证空配置零行为变化。 */
  public static final SearchExclusions NONE = new SearchExclusions(List.of());

  /** 归一化后的段分隔符（规则里统一写成 {@code /}）。 */
  private static final String PATH_SEPARATOR = "/";

  /** {@link String#split(String)} 的分隔模式（{@code /} 不是正则元字符，但按 P3C 也走常量）。 */
  private static final String PATH_SEPARATOR_REGEX = "/";

  /** Windows 风格的分隔符，配置里也接受。 */
  private static final String BACKSLASH = "\\";

  /** 归一化后的规则原文（用于结果里的排除说明），按配置顺序去重。 */
  private final List<String> rules;

  /** 与 {@link #rules} 一一对应的段序列，段已按 {@link #asciiLower} 归一，供尾部段匹配。 */
  private final List<List<String>> segmentRules;

  private SearchExclusions(List<List<String>> segmentRules) {
    this.segmentRules = segmentRules;
    List<String> display = new ArrayList<>(segmentRules.size());
    for (List<String> segments : segmentRules) {
      display.add(String.join("/", segments));
    }
    this.rules = List.copyOf(display);
  }

  /**
   * 归一化配置值：去掉首尾与重复的 {@code /}、跳过空白段与 {@code .}、按原顺序去重。全空即 {@link #NONE}。
   *
   * @param raw 配置里的原始规则（可含 null / 空白 / 反斜杠分隔符）
   */
  public static SearchExclusions of(List<String> raw) {
    if (raw == null || raw.isEmpty()) {
      return NONE;
    }
    LinkedHashSet<List<String>> unique = new LinkedHashSet<>();
    for (String rule : raw) {
      List<String> segments = normalize(rule);
      if (!segments.isEmpty()) {
        unique.add(segments);
      }
    }
    return unique.isEmpty() ? NONE : new SearchExclusions(List.copyOf(unique));
  }

  private static List<String> normalize(String rule) {
    if (rule == null) {
      return List.of();
    }
    List<String> segments = new ArrayList<>();
    // 同时接受 Windows 风格的反斜杠分隔：配置来自人写，不是文件系统路径。
    for (String part : rule.replace(BACKSLASH, PATH_SEPARATOR).split(PATH_SEPARATOR_REGEX)) {
      String trimmed = part.trim();
      if (!trimmed.isEmpty() && !".".equals(trimmed)) {
        segments.add(asciiLower(trimmed));
      }
    }
    return List.copyOf(segments);
  }

  /**
   * 逐字符 ASCII 小写（不用 {@code toLowerCase} / {@code equalsIgnoreCase}）：Unicode 大小写映射会让非 ASCII 字符被误判为
   * 同一段，且 findsecbugs 会报 {@code IMPROPER_UNICODE}。目录名的大小写不敏感语义只需要 ASCII 口径——这正与 Windows / macOS
   * 文件系统的实际行为一致（同先例：{@code ArtifactCategory#asciiLower}）。
   */
  private static String asciiLower(String value) {
    StringBuilder lowered = new StringBuilder(value.length());
    for (int i = 0; i < value.length(); i++) {
      char current = value.charAt(i);
      lowered.append(current >= 'A' && current <= 'Z' ? (char) (current + ('a' - 'A')) : current);
    }
    return lowered.toString();
  }

  /** 是否没有配置任何排除规则。 */
  public boolean isEmpty() {
    return rules.isEmpty();
  }

  /** 归一化后的规则（ASCII 小写、去重、顺序与配置一致），供结果里的排除说明使用。 */
  public List<String> rules() {
    return rules;
  }

  /** 目录（相对搜索根的路径）是否命中任一排除规则；搜索根本身永远不命中。 */
  public boolean excludes(Path relativeDirectory) {
    if (relativeDirectory == null || segmentRules.isEmpty()) {
      return false;
    }
    int count = relativeDirectory.getNameCount();
    for (List<String> rule : segmentRules) {
      if (rule.size() > count) {
        continue;
      }
      int offset = count - rule.size();
      boolean matched = true;
      for (int i = 0; i < rule.size(); i++) {
        String segment = relativeDirectory.getName(offset + i).toString();
        if (!asciiLower(segment).equals(rule.get(i))) {
          matched = false;
          break;
        }
      }
      if (matched) {
        return true;
      }
    }
    return false;
  }
}
