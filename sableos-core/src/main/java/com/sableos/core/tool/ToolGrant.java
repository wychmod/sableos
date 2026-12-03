package com.sableos.core.tool;

import com.sableos.core.profile.Profile;
import com.sableos.core.run.RunContext;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 单次运行的工具授权（021）：三权分离的载体。
 *
 * <p>{@code directTools} 决定当前运行能否直接执行；{@code delegatableTools} 只给 023 委派工单做上限校验，
 * <b>绝不参与</b>当前运行的直调并集；{@code discoverableCatalog} 决定 {@code discover_tools} 可检索的候选； {@code
 * revokedTools} 优先于其余三项（运行期撤权即时生效）。
 *
 * @param directTools 允许直接执行的工具名集合
 * @param delegatableTools 允许委派的工具名集合（不扩大直调范围）
 * @param discoverableCatalog 允许被按需发现的候选集合
 * @param revokedTools 运行期已显式撤销的工具名集合
 */
public record ToolGrant(
    Set<String> directTools,
    Set<String> delegatableTools,
    Set<String> discoverableCatalog,
    Set<String> revokedTools) {

  public ToolGrant {
    directTools = (directTools == null) ? Set.of() : Set.copyOf(directTools);
    delegatableTools = (delegatableTools == null) ? Set.of() : Set.copyOf(delegatableTools);
    discoverableCatalog =
        (discoverableCatalog == null) ? Set.of() : Set.copyOf(discoverableCatalog);
    revokedTools = (revokedTools == null) ? Set.of() : Set.copyOf(revokedTools);
  }

  /** 默认授权：直调 = Profile 声明的全部工具（含启用发现时的延迟目录与 discover_tools），无委派、无撤销。 */
  public static ToolGrant fromProfile(Profile profile) {
    if (profile == null) {
      return new ToolGrant(Set.of(), Set.of(), Set.of(), Set.of());
    }
    List<String> declared = profile.allDeclaredTools();
    return new ToolGrant(
        new LinkedHashSet<>(declared),
        Set.of(),
        new LinkedHashSet<>(profile.toolDiscovery().deferredTools()),
        Set.of());
  }

  /** 当前运行的实际授权：{@link RunContext} 显式收窄过就取它，否则按 Profile 派生（021 前向兼容）。 */
  public static ToolGrant effectiveFor(Profile profile) {
    RunContext context = RunContext.current();
    if (context != null && context.toolGrant() != null) {
      return context.toolGrant();
    }
    return fromProfile(profile);
  }

  /** 只缩不扩：直调与可发现目录同时与给定子集求交，委派与撤销原样保留。 */
  public ToolGrant narrowDirect(Set<String> allowedSubset) {
    Set<String> allowed = (allowedSubset == null) ? Set.of() : Set.copyOf(allowedSubset);
    return new ToolGrant(
        intersect(directTools, allowed),
        delegatableTools,
        intersect(discoverableCatalog, allowed),
        revokedTools);
  }

  /**
   * 与另一份授权求交，返回不强于当前授权的副本（执行入口的硬上限）。
   *
   * <p>直调、委派、可发现目录取交集；撤销集合取并集。传入 null 时返回自身。
   */
  public ToolGrant restrictTo(ToolGrant constraint) {
    if (constraint == null) {
      return this;
    }
    return new ToolGrant(
        intersect(directTools, constraint.directTools()),
        intersect(delegatableTools, constraint.delegatableTools()),
        intersect(discoverableCatalog, constraint.discoverableCatalog()),
        union(revokedTools, constraint.revokedTools()));
  }

  /** 运行期撤销一个工具，返回新授权（不可变，可安全被并发读取）。 */
  public ToolGrant revoke(String toolName) {
    if (toolName == null || toolName.isBlank() || revokedTools.contains(toolName)) {
      return this;
    }
    Set<String> next = new LinkedHashSet<>(revokedTools);
    next.add(toolName);
    return new ToolGrant(directTools, delegatableTools, discoverableCatalog, next);
  }

  private static Set<String> intersect(Set<String> left, Set<String> right) {
    Set<String> result = new LinkedHashSet<>(left);
    result.retainAll(right);
    return result;
  }

  private static Set<String> union(Set<String> left, Set<String> right) {
    Set<String> result = new LinkedHashSet<>(left);
    result.addAll(right);
    return result;
  }
}
