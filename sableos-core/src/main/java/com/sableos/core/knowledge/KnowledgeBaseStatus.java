package com.sableos.core.knowledge;

/** 知识库生命周期状态；删除中的库不再接受写入。 */
public enum KnowledgeBaseStatus {
  READY,
  DELETING
}
