package com.sableos.core.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.sableos.core.profile.Profile;
import com.sableos.core.run.RunContext;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 021 TC-021-01：执行期授权交集、撤权 / 不可用 / 未声明的精确拒绝原因与三权分离。 */
class ToolAuthorizationServiceTest {

  private static final String SESSION = "s-1";

  private final ToolCatalog catalog = new StubCatalog();
  private final ToolAuthorizationService service =
      new ToolAuthorizationService.ToolAuthorizationServiceImpl(catalog);

  @AfterEach
  void clearRunContext() {
    RunContext.open(null).close();
  }

  @Test
  @DisplayName("未注册工具 → UNKNOWN_TOOL，且不执行任何工具")
  void unknownToolDenied() {
    ToolAuthorizationDecision decision =
        service.authorizeExecution(
            profile(List.of()), ToolGrant.fromProfile(profile(List.of())), "nope");

    assertThat(decision.allowed()).isFalse();
    assertThat(decision.reason()).isEqualTo(ToolDenialReason.UNKNOWN_TOOL);
    assertThat(decision.message()).contains("[DENIED:UNKNOWN_TOOL]");
  }

  @Test
  @DisplayName("Profile 未声明 → PROFILE_NOT_DECLARED")
  void undeclaredToolDenied() {
    Profile profile = profile(List.of("t_other"));
    ToolAuthorizationDecision decision =
        service.authorizeExecution(profile, ToolGrant.fromProfile(profile), "t_undeclared");

    assertThat(decision.reason()).isEqualTo(ToolDenialReason.PROFILE_NOT_DECLARED);
    assertThat(decision.message()).contains("[DENIED:PROFILE_NOT_DECLARED]");
  }

  @Test
  @DisplayName("运行授权收窄 → RUN_GRANT_DENIED（委派权不参与直调）")
  void runGrantNarrowedDenied() {
    Profile profile = profile(List.of("t_ungranted"));
    ToolGrant grant = new ToolGrant(Set.of(), Set.of("t_ungranted"), Set.of(), Set.of());

    ToolAuthorizationDecision decision = service.authorizeExecution(profile, grant, "t_ungranted");

    assertThat(decision.reason()).isEqualTo(ToolDenialReason.RUN_GRANT_DENIED);
  }

  @Test
  @DisplayName("运行期撤权 → TOOL_REVOKED，即便已发现")
  void revokedToolDenied() {
    Profile profile = profile(List.of("t_revoked"));
    ToolGrant grant = ToolGrant.fromProfile(profile).revoke("t_revoked");

    ToolAuthorizationDecision decision = service.authorizeExecution(profile, grant, "t_revoked");

    assertThat(decision.reason()).isEqualTo(ToolDenialReason.TOOL_REVOKED);
  }

  @Test
  @DisplayName("注册表禁用 → TOOL_UNAVAILABLE")
  void unavailableToolDenied() {
    StubCatalog disabled = new StubCatalog();
    disabled.available = false;
    ToolAuthorizationService withDisabled =
        new ToolAuthorizationService.ToolAuthorizationServiceImpl(disabled);
    Profile profile = profile(List.of("t_disabled"));

    ToolAuthorizationDecision decision =
        withDisabled.authorizeExecution(profile, ToolGrant.fromProfile(profile), "t_disabled");

    assertThat(decision.reason()).isEqualTo(ToolDenialReason.TOOL_UNAVAILABLE);
  }

  @Test
  @DisplayName("三项齐全才放行，且从 Profile 派生的授权包含全部声明工具")
  void allConditionsSatisfied() {
    Profile profile = profile(List.of("t_ok"));
    ToolAuthorizationDecision decision =
        service.authorizeExecution(profile, ToolGrant.fromProfile(profile), "t_ok");

    assertThat(decision.allowed()).isTrue();
    assertThat(decision.reason()).isNull();
  }

  @Test
  @DisplayName("RunContext 里显式收窄的授权优先于 Profile 派生")
  void runContextGrantTakesPrecedence() {
    Profile profile = profile(List.of("t_ok"));
    RunContext context = context();
    try (RunContext.Scope ignored = RunContext.open(context)) {
      context.toolGrant(new ToolGrant(Set.of(), Set.of(), Set.of(), Set.of()));

      ToolAuthorizationDecision decision =
          service.authorizeExecution(profile, ToolGrant.effectiveFor(profile), "t_ok");

      assertThat(decision.reason()).isEqualTo(ToolDenialReason.RUN_GRANT_DENIED);
    }
  }

  @Test
  @DisplayName("未启用发现：可见工具保持 Profile 声明顺序，不追加 discover_tools")
  void visibleToolsLegacyOrder() {
    Profile profile = profile(List.of("t_b", "t_a"));
    SessionToolDiscoveryState state = new SessionToolDiscoveryState();
    state.markDiscovered(SESSION, List.of("t_hidden"));

    List<SableTool> visible =
        service.visibleToolsForPrompt(profile, ToolGrant.fromProfile(profile), state, SESSION);

    assertThat(visible).extracting(SableTool::getName).containsExactly("t_b", "t_a");
  }

  @Test
  @DisplayName("未启用发现：可见工具仍按运行授权收窄并过滤不可用项")
  void visibleToolsLegacyRespectsGrantAndAvailability() {
    Profile profile = profile(List.of("t_a", "t_b"));
    ToolGrant narrowed = new ToolGrant(Set.of("t_a"), Set.of(), Set.of(), Set.of());

    List<SableTool> visible =
        service.visibleToolsForPrompt(profile, narrowed, new SessionToolDiscoveryState(), SESSION);

    assertThat(visible).extracting(SableTool::getName).containsExactly("t_a");

    StubCatalog disabled = new StubCatalog();
    disabled.available = false;
    ToolAuthorizationService withDisabled =
        new ToolAuthorizationService.ToolAuthorizationServiceImpl(disabled);

    assertThat(
            withDisabled.visibleToolsForPrompt(
                profile, ToolGrant.fromProfile(profile), new SessionToolDiscoveryState(), SESSION))
        .isEmpty();
  }

  @Test
  @DisplayName("启用发现：首轮仅常用 + discover_tools，延迟工具发现后才按声明序追加")
  void visibleToolsDiscovery() {
    Profile profile = discoveryProfile();
    SessionToolDiscoveryState state = new SessionToolDiscoveryState();
    ToolGrant grant = ToolGrant.fromProfile(profile);
    List<SableTool> first = service.visibleToolsForPrompt(profile, grant, state, SESSION);
    assertThat(first)
        .extracting(SableTool::getName)
        .containsExactly("common_read", Profile.TOOL_DISCOVERY_TOOL);

    state.markDiscovered(SESSION, List.of("billing_query"));
    List<SableTool> second = service.visibleToolsForPrompt(profile, grant, state, SESSION);

    assertThat(second)
        .extracting(SableTool::getName)
        .containsExactly("common_read", Profile.TOOL_DISCOVERY_TOOL, "billing_query");
    // 其它会话不受影响
    assertThat(service.visibleToolsForPrompt(profile, grant, state, "s-2"))
        .extracting(SableTool::getName)
        .containsExactly("common_read", Profile.TOOL_DISCOVERY_TOOL);
  }

  @Test
  @DisplayName("已发现但被撤权的延迟工具下一轮自动消失")
  void discoveredButRevokedDisappears() {
    Profile profile = discoveryProfile();
    SessionToolDiscoveryState state = new SessionToolDiscoveryState();
    state.markDiscovered(SESSION, List.of("billing_query"));
    ToolGrant revoked = ToolGrant.fromProfile(profile).revoke("billing_query");

    List<SableTool> visible = service.visibleToolsForPrompt(profile, revoked, state, SESSION);

    assertThat(visible).extracting(SableTool::getName).doesNotContain("billing_query");
  }

  @Test
  @DisplayName("discoverableTools 只返回获准且可用的延迟工具，未授权项零泄露")
  void discoverableToolsFiltered() {
    Profile profile = discoveryProfile();
    List<SableTool> discoverable =
        service.discoverableTools(profile, ToolGrant.fromProfile(profile));

    assertThat(discoverable)
        .extracting(SableTool::getName)
        .containsExactly("billing_query", "crm_lookup");
  }

  private static Profile profile(List<String> tools) {
    return new Profile(
        "ops-agent",
        "测试",
        null,
        new Profile.ProviderRef("deepseek", "deepseek-chat", null),
        tools,
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(null, null));
  }

  private static Profile discoveryProfile() {
    return new Profile(
        "discovery-agent",
        "测试",
        null,
        new Profile.ProviderRef("deepseek", "deepseek-chat", null),
        List.of("common_read"),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(null, null),
        Profile.ToolDiscoveryConfig.enabled(List.of("billing_query", "crm_lookup")));
  }

  private static RunContext context() {
    return new RunContext(
        "run-1",
        null,
        SESSION,
        "cli",
        null,
        null,
        null,
        mock(com.sableos.core.run.RunEventSink.class));
  }

  /** 注册表桩：t_*、discover_tools 与发现场景的业务工具都存在，可整体切换可用性。 */
  private static final class StubCatalog implements ToolCatalog {

    private static final Set<String> KNOWN =
        Set.of("common_read", "billing_query", "crm_lookup", "discover_tools");

    private boolean available = true;

    @Override
    public List<SableTool> toolsFor(Profile profile) {
      return List.of();
    }

    @Override
    public SableTool find(String name) {
      if (name == null) {
        return null;
      }
      if (name.startsWith("t_") || KNOWN.contains(name)) {
        return new StubTool(name);
      }
      return null;
    }

    @Override
    public boolean isAvailable(String name) {
      return available;
    }
  }

  private static final class StubTool implements SableTool {

    private final String name;

    private StubTool(String name) {
      this.name = name;
    }

    @Override
    public String getName() {
      return name;
    }

    @Override
    public String getDescription() {
      return name + " 描述";
    }

    @Override
    public String getInputSchema() {
      return "{\"type\":\"object\"}";
    }

    @Override
    public ToolResult execute(com.fasterxml.jackson.databind.JsonNode input) {
      throw new AssertionError("授权测试不得执行工具");
    }
  }
}
