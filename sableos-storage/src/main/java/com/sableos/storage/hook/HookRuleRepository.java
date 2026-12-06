package com.sableos.storage.hook;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * {@code hook_rules} 表的 Spring Data JPA 仓库（029）。
 *
 * <p>所有列表查询都带确定性排序 {@code priority ASC, created_at ASC, id ASC}， 与 {@code
 * HookRule.DETERMINISTIC_ORDER} 及 data-model §2.1 完全一致，引擎可直接构建内存快照。
 */
public interface HookRuleRepository extends JpaRepository<HookRuleEntity, String> {

  List<HookRuleEntity> findAllByOrderByPriorityAscCreatedAtAscIdAsc();

  List<HookRuleEntity> findByEnabledTrueOrderByPriorityAscCreatedAtAscIdAsc();

  Optional<HookRuleEntity> findByName(String name);

  long countByHookPointAndEnabledTrue(String hookPoint);
}
