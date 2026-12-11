package com.sableos.core.prompt;

import com.sableos.core.filechange.ReadFileVersionTag;

/**
 * 「旧文件读取结果」在模型可见副本上的状态说明（044）。
 *
 * <p>只在<b>模型可见副本</b>上追加，会话消息（{@code sessions.messages_json}）与审计原文 （{@code
 * tool_invocations.result_json}）保持不变。文案固定，便于模型识别与回归断言：
 *
 * <ul>
 *   <li>已变更：{@code [历史版本：文件已变更，当前内容需重新读取]}
 *   <li>已删除：{@code [历史版本：文件已删除，当前不再存在]}
 *   <li>无法确认：{@code [历史版本：无法确认版本，当前内容需重新读取]}
 * </ul>
 *
 * <p>未变更时<b>不追加任何文本</b>，保证「文件未变时 prompt 与改动前逐字节一致」。
 *
 * <p>无论核验结论如何，尾部版本元信息一律<b>剥离</b>：它是给组装期核验用的机读数据，不应该占用模型上下文。
 */
public final class StaleReadNotice {

  /** 已变更状态说明的固定前缀（模型可见）。 */
  public static final String CHANGED_PREFIX = "[历史版本：文件已变更，当前内容需重新读取]";

  /** 已删除状态说明的固定前缀。 */
  public static final String DELETED_PREFIX = "[历史版本：文件已删除，当前不再存在]";

  /** 无法确认版本时的固定前缀。 */
  public static final String UNVERIFIABLE_PREFIX = "[历史版本：无法确认版本，当前内容需重新读取]";

  private StaleReadNotice() {}

  /** 只剥离版本元信息（不核验时的模型可见正文）。 */
  public static String stripMeta(String content) {
    return ReadFileVersionTag.strip(content);
  }

  /**
   * 生成状态说明行。
   *
   * @param verification 核验结论
   * @param path 模型请求的路径原文
   * @param startLine 本次读取的首行（0 表示未知）
   * @param endLine 本次读取的末行（0 表示未知）
   * @return 状态说明；未变更或结论为空时返回 {@code null}
   */
  public static String format(
      ReadStalenessChecker.Verification verification, String path, int startLine, int endLine) {
    String prefix = prefixOf(verification);
    if (prefix == null) {
      return null;
    }
    StringBuilder out = new StringBuilder(prefix);
    if (path != null && !path.isBlank()) {
      out.append(" 路径: ").append(path);
    }
    if (startLine > 0) {
      out.append("（原读取行范围 ").append(startLine);
      if (endLine >= startLine) {
        out.append('–').append(endLine);
      }
      out.append("）");
    }
    return out.toString();
  }

  /** 状态说明的固定前缀；未变更或结论为空时返回 {@code null}。 */
  public static String prefixOf(ReadStalenessChecker.Verification verification) {
    if (verification == null) {
      return null;
    }
    return switch (verification) {
      case CHANGED -> CHANGED_PREFIX;
      case DELETED -> DELETED_PREFIX;
      case UNVERIFIABLE -> UNVERIFIABLE_PREFIX;
      case UNCHANGED -> null;
    };
  }
}
