package com.sableos.core.filechange;

/** 变更归属（025）。 */
public enum FileChangeAttribution {

  /** 经由 {@code FileTools} + {@code ProtectedFileCommitter} 提交并留存版本快照，可进入安全回退候选集。 */
  CONFIRMED,

  /** 通过 Shell 或外部进程产生的未确认变更：仅在预览与报告中提示未覆盖，<b>绝不</b>自动回退。 */
  UNCONFIRMED
}
