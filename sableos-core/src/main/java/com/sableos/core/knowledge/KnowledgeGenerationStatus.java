package com.sableos.core.knowledge;

/** 索引代状态：BUILDING -> READY -> ACTIVE；失败进入 FAILED，旧代切出后进入 RETIRED。 */
public enum KnowledgeGenerationStatus {
  BUILDING,
  READY,
  ACTIVE,
  FAILED,
  RETIRED
}
