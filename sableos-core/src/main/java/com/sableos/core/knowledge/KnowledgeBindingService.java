package com.sableos.core.knowledge;

import java.util.List;
import java.util.Set;

/** Agent 与知识库的显式绑定查询（唯一真相源由 AGENT.md 的 knowledge_bases 派生）。 */
public interface KnowledgeBindingService {

  /** 当前 Agent 绑定的知识库 ID；未绑定返回空集。 */
  Set<String> boundKnowledgeBases(String agentName);

  /** 指定 Agent 是否有权检索该知识库。 */
  boolean isBound(String agentName, String kbId);

  /** 所有显式引用该知识库的 Agent 名（升序）；用于删除保护。 */
  default List<String> boundAgents(String kbId) {
    return List.of();
  }
}
