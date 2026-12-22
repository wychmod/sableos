package com.sableos.boot.knowledge;

import com.sableos.knowledge.ProfileKnowledgeBindingServiceImpl;
import org.springframework.beans.factory.SmartInitializingSingleton;

/** 所有单例就绪后校验 AGENT.md 的知识库引用；失败即阻断启动。 */
public final class KnowledgeBindingStartupValidator implements SmartInitializingSingleton {

  private final ProfileKnowledgeBindingServiceImpl bindings;
  private final boolean enabled;

  public KnowledgeBindingStartupValidator(
      ProfileKnowledgeBindingServiceImpl bindings, boolean enabled) {
    this.bindings = bindings;
    this.enabled = enabled;
  }

  @Override
  public void afterSingletonsInstantiated() {
    if (enabled) {
      bindings.validateAllBindings();
    }
  }
}
