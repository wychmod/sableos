package com.sableos.knowledge.parser;

/** PDF 页码与归一化正文偏移的边界（页码从 1 开始，offset 为字符偏移）。 */
public record PageBoundary(int pageNumber, int startOffset) {

  public PageBoundary {
    if (pageNumber < 1 || startOffset < 0) {
      throw new IllegalArgumentException("页码必须 ≥ 1 且偏移不能为负");
    }
  }
}
