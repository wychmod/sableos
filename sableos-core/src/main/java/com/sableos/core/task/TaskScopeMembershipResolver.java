package com.sableos.core.task;

import com.sableos.core.security.Principal;
import java.util.Optional;

/**
 * 解析主体在指定协作范围内的角色（024）。非成员返回 {@link Optional#empty()}。
 *
 * <p>实现顺序：系统管理员 → 配置 / 运行期显式注册的角色 → 023 工单归属继承（工单发起人视为 {@link TaskScopeRole#LEAD}）。 刻意不做多租户组织树与
 * SSO（宪章 VIII 范围收敛）。
 */
public interface TaskScopeMembershipResolver {

  /**
   * @param principal 服务端已验证主体
   * @param scopeId 范围标识
   * @param scopeType 范围类型
   * @return 该主体在此范围的角色；非成员为空
   */
  Optional<TaskScopeRole> resolveRole(Principal principal, String scopeId, TaskScopeType scopeType);
}
