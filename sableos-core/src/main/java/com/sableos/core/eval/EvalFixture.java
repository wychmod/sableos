package com.sableos.core.eval;

/**
 * 一道题的只读样本（059 FR-004）：运行前复制到临时工作区，源文件不写不移动。
 *
 * @param path 复制到临时工作区后的相对路径（{@code /} 分隔，不允许 {@code ..} 或绝对路径）
 * @param source 只读来源路径，相对仓库根（解析期由 {@code EvalSuiteLoader} 归一）
 * @param maxBytes 允许的最大字节数；{@code null} 表示不设上限（仍受仓库 max-file 常识约束）
 */
public record EvalFixture(String path, String source, Long maxBytes) {

  public EvalFixture {
    path = path == null ? "" : path.trim().replace('\\', '/');
    source = source == null ? "" : source.trim().replace('\\', '/');
  }

  /** 是否设置了字节上限。 */
  public boolean hasMaxBytes() {
    return maxBytes != null;
  }
}
