package com.sableos.web.api.dto;

/** 发起一次运行。interactive 默认为 false；waitTimeoutSeconds 为空时用服务端默认值。 */
public record StartRunRequest(String content, Boolean interactive, Integer waitTimeoutSeconds) {

  /** 既有调用兼容：非交互。 */
  public StartRunRequest(String content) {
    this(content, Boolean.FALSE, null);
  }
}
