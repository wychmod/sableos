package com.sableos.core.knowledge;

import java.io.Serial;
import java.util.List;
import java.util.Objects;

/** 知识库仍被 Agent 引用：REST 固定映射为 409 + boundAgents。 */
public final class KnowledgeBaseInUseException extends RuntimeException {

  @Serial private static final long serialVersionUID = 1L;

  private final String kbId;
  private final List<String> boundAgents;

  public KnowledgeBaseInUseException(String kbId, List<String> boundAgents) {
    super("KNOWLEDGE_BASE_IN_USE: 知识库仍被 Agent 引用：" + kbId);
    this.kbId = Objects.requireNonNull(kbId, "kbId");
    this.boundAgents = boundAgents == null ? List.of() : List.copyOf(boundAgents);
  }

  public KnowledgeErrorCode code() {
    return KnowledgeErrorCode.KNOWLEDGE_BASE_IN_USE;
  }

  public String kbId() {
    return kbId;
  }

  public List<String> boundAgents() {
    return boundAgents;
  }
}
