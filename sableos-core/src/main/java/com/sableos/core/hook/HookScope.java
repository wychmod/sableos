package com.sableos.core.hook;

import java.util.List;

/**
 * Hook 适用范围：Profile 名单与工具名单。空集合表示该维度匹配全部对象。
 *
 * <p>{@link HookPoint#RUN_END} 只核对 Profile 名单，忽略工具名单。
 */
public record HookScope(List<String> profileNames, List<String> toolNames) {

  /** 匹配所有 Profile 与所有工具。 */
  public static final HookScope ALL = new HookScope(List.of(), List.of());

  public HookScope {
    profileNames = (profileNames == null) ? List.of() : List.copyOf(profileNames);
    toolNames = (toolNames == null) ? List.of() : List.copyOf(toolNames);
  }

  /** 判断该范围是否覆盖给定节点、Profile 与工具。 */
  public boolean matches(HookPoint point, String profileName, String toolName) {
    if (!matchesProfile(profileName)) {
      return false;
    }
    return point == HookPoint.RUN_END || matchesTool(toolName);
  }

  private boolean matchesProfile(String profileName) {
    if (profileNames.isEmpty()) {
      return true;
    }
    if (profileName == null) {
      return false;
    }
    return profileNames.contains(profileName);
  }

  private boolean matchesTool(String toolName) {
    if (toolNames.isEmpty()) {
      return true;
    }
    if (toolName == null) {
      return false;
    }
    return toolNames.contains(toolName);
  }
}
