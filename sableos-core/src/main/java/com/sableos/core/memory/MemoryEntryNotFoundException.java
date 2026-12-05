package com.sableos.core.memory;

/** 长期记忆条目不存在或不属于目标 Agent（027 → HTTP 404）。message 为固定话术，不回显调用方输入。 */
public class MemoryEntryNotFoundException extends RuntimeException {

  public MemoryEntryNotFoundException() {
    super("长期记忆条目不存在");
  }
}
