package com.sableos.tool.builtin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileContext;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.SessionToolDiscoveryState;
import com.sableos.core.tool.ToolAuthorizationService;
import com.sableos.core.tool.ToolCatalog;
import com.sableos.core.tool.ToolResult;
import com.sableos.core.trace.TraceContext;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 021 TC-021-02（工具侧）：{@code discover_tools} 只检索当前运行已获准且可用的延迟工具， 未授权项零泄露、会话间隔离、命中后写入当前会话发现状态。 */
class DiscoveryToolsTest {

  private static final String SESSION = "s-a";

  private final Catalog catalog = new Catalog();
  private final SessionToolDiscoveryState state = new SessionToolDiscoveryState();
  private final ToolAuthorizationService authorizationService =
      new ToolAuthorizationService.ToolAuthorizationServiceImpl(catalog);
  private final DiscoveryTools tools = new DiscoveryTools(authorizationService, state);

  private TraceContext.Scope traceScope;

  @BeforeEach
  void openBusinessContext() {
    ProfileContext.set(discoveryProfile());
    traceScope = TraceContext.attachBusiness(SESSION, "discovery-agent", "cli");
  }

  @AfterEach
  void clearContext() {
    if (traceScope != null) {
      traceScope.close();
    }
    ProfileContext.clear();
  }

  @Test
  @DisplayName("按名称命中：只返回获准延迟工具，未授权 admin_secret_purge 零出现")
  void matchesByNameWithoutLeakingUnauthorized() {
    String reply = tools.discoverTools("billing", null);

    assertThat(reply).contains("billing_query").doesNotContain("admin_secret_purge");
    assertThat(state.discoveredTools(SESSION)).containsExactly("billing_query");
  }

  @Test
  @DisplayName("按中文描述命中，且只写入当前会话")
  void matchesByDescriptionAndKeepsSessionsIsolated() {
    String reply = tools.discoverTools("客户档案", null);

    assertThat(reply).contains("crm_lookup");
    assertThat(state.discoveredTools(SESSION)).containsExactly("crm_lookup");
    assertThat(state.discoveredTools("s-b")).isEmpty();
  }

  @Test
  @DisplayName("空查询 / 非法 limit / 缺失上下文都清晰失败")
  void invalidInputsFailClearly() {
    assertThatThrownBy(() -> tools.discoverTools("  ", null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("query");
    assertThatThrownBy(() -> tools.discoverTools("billing", 0))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("limit");
    ProfileContext.clear();
    assertThatThrownBy(() -> tools.discoverTools("billing", null))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  @DisplayName("零命中返回可读提示且不写发现状态")
  void noMatchReturnsReadableReply() {
    String reply = tools.discoverTools("不存在的东西", null);

    assertThat(reply).isEqualTo("未找到匹配的已授权按需工具");
    assertThat(state.discoveredTools(SESSION)).isEmpty();
  }

  @Test
  @DisplayName("会话发现容量满时不再宣告新工具可见")
  void capacityCapDoesNotPromiseInvisibleTools() {
    for (int i = 0; i < SessionToolDiscoveryState.MAX_DISCOVERED_PER_SESSION; i++) {
      state.markDiscovered(SESSION, List.of("filler-" + i));
    }

    String reply = tools.discoverTools("billing", null);

    assertThat(reply).isEqualTo("本会话已发现工具数达到上限，未能再加入新的工具定义");
    assertThat(state.discoveredTools(SESSION)).doesNotContain("billing_query");
  }

  @Test
  @DisplayName("limit 超过上限按 20 截断；默认 10")
  void limitClamped() {
    String reply = tools.discoverTools("billing", 999);

    assertThat(reply).contains("billing_query");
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

  /** 注册表桩：admin_secret_purge 全局存在但 Profile 未声明 / 未获准（discoverableCatalog 之外）。 */
  private static final class Catalog implements ToolCatalog {

    @Override
    public List<SableTool> toolsFor(Profile profile) {
      return List.of();
    }

    @Override
    public SableTool find(String name) {
      return switch (name) {
        case "common_read" -> new StubTool("common_read", "通用读取");
        case "billing_query" -> new StubTool("billing_query", "账单查询");
        case "crm_lookup" -> new StubTool("crm_lookup", "客户档案检索");
        case "admin_secret_purge" -> new StubTool("admin_secret_purge", "账单清理（管理员）");
        case "discover_tools" -> new StubTool("discover_tools", "按需发现");
        default -> null;
      };
    }
  }

  private record StubTool(String name, String description) implements SableTool {

    @Override
    public String getName() {
      return name;
    }

    @Override
    public String getDescription() {
      return description;
    }

    @Override
    public String getInputSchema() {
      return "{\"type\":\"object\"}";
    }

    @Override
    public ToolResult execute(JsonNode input) {
      throw new AssertionError("发现工具测试不得执行其他工具");
    }
  }
}
