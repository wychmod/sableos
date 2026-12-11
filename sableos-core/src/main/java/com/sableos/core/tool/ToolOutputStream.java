package com.sableos.core.tool;

/** 工具增量输出所属的通道。事件负载里用小写取值（{@code stdout} / {@code stderr}）。 */
public enum ToolOutputStream {
  STDOUT("stdout"),
  STDERR("stderr");

  private final String wireName;

  ToolOutputStream(String wireName) {
    this.wireName = wireName;
  }

  /** 事件负载里的取值，与 039 结果 JSON 的键名同源。 */
  public String wireName() {
    return wireName;
  }
}
