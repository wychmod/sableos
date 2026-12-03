package com.sableos.core.tool;

import com.sableos.core.profile.Profile;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * 工具集合的前向契约（依赖倒置）：按 Profile 过滤与按名解析（技术方案 §6.2）。
 *
 * <p>真实现（{@code ToolRegistry} 与三档接入）归 20 节 {@code sableos-tool}；本节 core 内定义契约，boot 装配空实现
 * （无工具环境下模型要求调工具按「未注册」失败处理）。
 */
public interface ToolCatalog {

  /** 本次 Profile 可用的工具（按 Profile 声明的工具集过滤）；空列表合法（无工具）。 */
  List<SableTool> toolsFor(Profile profile);

  /** 按工具名解析；未解析到返回 null（由 {@code ToolExecutor} 转「未注册」失败结果）。 */
  SableTool find(String name);

  /**
   * 工具当前是否可用（021）：已注册且未禁用 / 未因依赖失联被摘除。
   *
   * <p>默认实现等价于「已注册」；{@code ToolRegistry} 覆盖为同时检查运行期禁用集合。
   */
  default boolean isAvailable(String name) {
    return find(name) != null;
  }

  /** 按名集合过滤（021，保序，忽略未注册项），供授权与发现服务复用。 */
  default List<SableTool> findAll(Collection<String> names) {
    if (names == null || names.isEmpty()) {
      return List.of();
    }
    List<SableTool> result = new ArrayList<>(names.size());
    for (String name : names) {
      SableTool tool = find(name);
      if (tool != null) {
        result.add(tool);
      }
    }
    return List.copyOf(result);
  }
}
