package com.sableos.core.hook;

import java.util.List;
import java.util.Optional;

/**
 * Hook 规则持久化契约（依赖倒置）：由 {@code sableos-storage} 提供 JPA 实现。
 *
 * <p>所有列表方法必须返回按 {@code (priority ASC, createdAt ASC, id ASC)} 排序的结果， 供引擎直接构建内存快照。
 */
public interface HookRuleStore {

  /** 返回全部规则。 */
  List<HookRule> listAll();

  /** 仅返回已启用规则。 */
  List<HookRule> listEnabled();

  Optional<HookRule> findById(String hookId);

  Optional<HookRule> findByName(String name);

  HookRule save(HookRule rule);

  boolean deleteById(String hookId);

  long countEnabledByHookPoint(HookPoint hookPoint);
}
