package com.sableos.knowledge;

import com.sableos.core.knowledge.ChunkStore;
import com.sableos.core.knowledge.KnowledgeBindingService;
import com.sableos.core.knowledge.KnowledgeErrorCode;
import com.sableos.core.knowledge.KnowledgeException;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileRegistry;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/** 从 Profile 的 {@code knowledge_bases} 派生绑定；存在性校验使用 ChunkStore 作为唯一事实源。 */
public final class ProfileKnowledgeBindingServiceImpl implements KnowledgeBindingService {

  private final Supplier<ProfileRegistry> profiles;
  private final ChunkStore store;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：ChunkStore 是 Boot 注入的共享协作者，本类只调用其方法、不返回该字段，也不修改其内部状态。"
              + "撤销条件：新增返回 store 的访问器或在本类替换 store 引用。")
  public ProfileKnowledgeBindingServiceImpl(Supplier<ProfileRegistry> profiles, ChunkStore store) {
    this.profiles = profiles;
    this.store = store;
  }

  @Override
  public Set<String> boundKnowledgeBases(String agentName) {
    if (agentName == null || agentName.isBlank()) {
      return Set.of();
    }
    ProfileRegistry registry = profiles.get();
    if (registry == null) {
      return Set.of();
    }
    Profile profile = registry.get(agentName);
    return profile == null ? Set.of() : Set.copyOf(new LinkedHashSet<>(profile.knowledgeBases()));
  }

  @Override
  public boolean isBound(String agentName, String kbId) {
    return kbId != null && boundKnowledgeBases(agentName).contains(kbId);
  }

  @Override
  public List<String> boundAgents(String kbId) {
    if (kbId == null || kbId.isBlank()) {
      return List.of();
    }
    ProfileRegistry registry = profiles.get();
    if (registry == null) {
      return List.of();
    }
    List<String> agents = new ArrayList<>();
    for (Profile profile : registry.all()) {
      if (profile.knowledgeBases().contains(kbId)) {
        agents.add(profile.name());
      }
    }
    agents.sort(Comparator.naturalOrder());
    return List.copyOf(agents);
  }

  /** 启动期全量校验：任一 Agent 引用了不存在的知识库即快速失败（坏 Agent 由 AgentLoader 先丢弃）。 */
  public void validateAllBindings() {
    ProfileRegistry registry = profiles.get();
    if (registry == null) {
      return;
    }
    for (Profile profile : registry.all()) {
      for (String kbId : profile.knowledgeBases()) {
        if (store.findKnowledgeBase(kbId).isEmpty()) {
          throw new KnowledgeException(
              KnowledgeErrorCode.KNOWLEDGE_BASE_NOT_FOUND,
              "Agent " + profile.name() + " 绑定的知识库不存在：" + kbId);
        }
      }
    }
  }
}
