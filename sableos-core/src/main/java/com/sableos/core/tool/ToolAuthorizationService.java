package com.sableos.core.tool;

import com.sableos.core.profile.Profile;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 工具授权与发现的核心契约（021）：执行期授权交集、有效范围解析与提示词可见工具过滤的唯一收口。
 *
 * <p>三权分离：{@link ToolGrant#directTools()} 决定直调，{@link ToolGrant#delegatableTools()} 只服务 023
 * 委派、{@link SessionToolDiscoveryState} 只控制可见性。任何一路都不扩大执行权。
 */
public interface ToolAuthorizationService {

  /**
   * 每次工具正式执行前实时裁决。判定顺序固定：存在性 → Profile 声明 → Grant 直调 → 撤权 → 可用性。
   *
   * @param profile 当前 Agent 配置
   * @param grant 本次运行授权；null 视为空授权
   * @param toolName 模型请求的工具名（原样，不做大小写归一）
   * @return 允许或带精确原因码的拒绝
   */
  ToolAuthorizationDecision authorizeExecution(Profile profile, ToolGrant grant, String toolName);

  /** 计算当前运行有效工具范围（提示词与 discover_tools 共用）。 */
  EffectiveToolScope resolveScope(Profile profile, ToolGrant grant);

  /** 当前允许通过 {@code discover_tools} 检索的延迟工具（已完成授权交集与可用性过滤，保声明顺序）。 */
  List<SableTool> discoverableTools(Profile profile, ToolGrant grant);

  /**
   * 本轮发给模型的可见工具列表：未启用发现时按 {@code profile.tools()} 原序过滤（既有行为）；启用后发现 = 常用 + {@code discover_tools} +
   * (已发现 ∩ 仍授权的延迟工具)，延迟部分按声明顺序稳定追加。
   */
  List<SableTool> visibleToolsForPrompt(
      Profile profile, ToolGrant grant, SessionToolDiscoveryState discoveryState, String sessionId);

  /** 默认实现：目录查找 + Profile 声明 + 授权交集 + 可用性的纯内存求值。 */
  final class ToolAuthorizationServiceImpl implements ToolAuthorizationService {

    /** 拒绝消息前缀（审计与结果共用，便于按原因码检索）。 */
    static final String DENIED_PREFIX = "[DENIED:";

    private final ToolCatalog catalog;

    public ToolAuthorizationServiceImpl(ToolCatalog catalog) {
      this.catalog = catalog;
    }

    @Override
    public ToolAuthorizationDecision authorizeExecution(
        Profile profile, ToolGrant grant, String toolName) {
      ToolGrant effectiveGrant = (grant == null ? new ToolGrant(null, null, null, null) : grant);
      if (catalog.find(toolName) == null) {
        return deny(ToolDenialReason.UNKNOWN_TOOL, "未注册的工具：", toolName);
      }
      if (profile == null || !profile.allDeclaredTools().contains(toolName)) {
        return deny(ToolDenialReason.PROFILE_NOT_DECLARED, "当前 Profile 未声明工具：", toolName);
      }
      if (!effectiveGrant.directTools().contains(toolName)) {
        return deny(ToolDenialReason.RUN_GRANT_DENIED, "本次运行授权不包含工具：", toolName);
      }
      if (effectiveGrant.revokedTools().contains(toolName)) {
        return deny(ToolDenialReason.TOOL_REVOKED, "工具已被撤销权限：", toolName);
      }
      if (!catalog.isAvailable(toolName)) {
        return deny(ToolDenialReason.TOOL_UNAVAILABLE, "工具当前已禁用或依赖服务不可用：", toolName);
      }
      return ToolAuthorizationDecision.allow();
    }

    @Override
    public EffectiveToolScope resolveScope(Profile profile, ToolGrant grant) {
      if (profile == null) {
        return new EffectiveToolScope(null, false, Set.of(), Set.of(), Set.of());
      }
      ToolGrant effectiveGrant = (grant == null ? ToolGrant.fromProfile(profile) : grant);
      boolean discoveryEnabled = profile.toolDiscovery().enabled();
      Set<String> activeDirect = new LinkedHashSet<>(effectiveGrant.directTools());
      activeDirect.removeAll(effectiveGrant.revokedTools());
      Set<String> declared = new LinkedHashSet<>(profile.allDeclaredTools());
      Set<String> allDirect = new LinkedHashSet<>();
      for (String name : declared) {
        if (activeDirect.contains(name) && catalog.isAvailable(name)) {
          allDirect.add(name);
        }
      }
      Set<String> eager = new LinkedHashSet<>();
      for (String name : profile.tools()) {
        if (allDirect.contains(name)) {
          eager.add(name);
        }
      }
      if (discoveryEnabled && allDirect.contains(Profile.TOOL_DISCOVERY_TOOL)) {
        eager.add(Profile.TOOL_DISCOVERY_TOOL);
      }
      Set<String> deferred = new LinkedHashSet<>();
      if (discoveryEnabled) {
        for (String name : profile.toolDiscovery().deferredTools()) {
          if (allDirect.contains(name)
              && effectiveGrant.discoverableCatalog().contains(name)
              && !profile.tools().contains(name)) {
            deferred.add(name);
          }
        }
      }
      return new EffectiveToolScope(profile.name(), discoveryEnabled, eager, deferred, allDirect);
    }

    @Override
    public List<SableTool> discoverableTools(Profile profile, ToolGrant grant) {
      EffectiveToolScope scope = resolveScope(profile, grant);
      if (!scope.discoveryEnabled()) {
        return List.of();
      }
      return catalog.findAll(scope.deferredExecutableTools());
    }

    @Override
    public List<SableTool> visibleToolsForPrompt(
        Profile profile,
        ToolGrant grant,
        SessionToolDiscoveryState discoveryState,
        String sessionId) {
      if (profile == null) {
        return List.of();
      }
      EffectiveToolScope scope = resolveScope(profile, grant);
      if (!scope.discoveryEnabled()) {
        // 未启用发现：保持 Profile 声明顺序，但仍按运行授权交集 + 可用性过滤。
        return catalog.findAll(scope.eagerExecutableTools());
      }
      java.util.LinkedHashSet<String> visible =
          new java.util.LinkedHashSet<>(scope.eagerExecutableTools());
      if (discoveryState != null && sessionId != null) {
        for (String name : profile.toolDiscovery().deferredTools()) {
          if (scope.deferredExecutableTools().contains(name)
              && discoveryState.discoveredTools(sessionId).contains(name)) {
            visible.add(name);
          }
        }
      }
      return catalog.findAll(visible);
    }

    private static ToolAuthorizationDecision deny(
        ToolDenialReason reason, String message, String toolName) {
      return ToolAuthorizationDecision.deny(
          reason, DENIED_PREFIX + reason.name() + "] " + message + toolName);
    }
  }
}
