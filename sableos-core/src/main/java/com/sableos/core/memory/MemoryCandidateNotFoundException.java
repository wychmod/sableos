package com.sableos.core.memory;

/** 候选不存在或不属于目标 Agent（027 → HTTP 404）。message 为固定话术，不回显调用方输入。 */
public class MemoryCandidateNotFoundException extends RuntimeException {

  public MemoryCandidateNotFoundException() {
    super("记忆候选不存在");
  }
}
