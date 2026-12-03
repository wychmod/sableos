package com.sableos.core.agent;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.profile.Profile;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 021：{@code AGENT.md} 可选 {@code tool_discovery} 段的解析与校验。 */
class AgentLoaderToolDiscoveryTest {

  private AgentLoader loader() {
    return new AgentLoader(java.nio.file.Path.of("."), Set.of("deepseek"));
  }

  @Test
  @DisplayName("缺省 tool_discovery：发现关闭、延迟目录为空，allDeclaredTools 等于 tools")
  void absentTogglesOff() {
    Profile profile = loader().deriveProfile("ops-agent", markdownWithoutDiscovery());

    assertThat(profile.toolDiscovery().enabled()).isFalse();
    assertThat(profile.toolDiscovery().deferredTools()).isEmpty();
    assertThat(profile.allDeclaredTools()).containsExactly("read_file");
  }

  @Test
  @DisplayName("enabled=true：延迟目录去重保序、与常用工具取差集，allDeclaredTools 追加 discover_tools")
  void enabledParsesDeferred() {
    Profile profile = loader().deriveProfile("ops-agent", markdownWithDiscovery(true));

    assertThat(profile.toolDiscovery().enabled()).isTrue();
    assertThat(profile.toolDiscovery().deferredTools())
        .containsExactly("billing_query", "crm_lookup");
    assertThat(profile.allDeclaredTools())
        .containsExactly("read_file", "discover_tools", "billing_query", "crm_lookup");
  }

  @Test
  @DisplayName("enabled=false：即使声明了 deferred_tools 也整体忽略，保持既有行为")
  void disabledIgnoresDeferred() {
    Profile profile = loader().deriveProfile("ops-agent", markdownWithDiscovery(false));

    assertThat(profile.toolDiscovery().enabled()).isFalse();
    assertThat(profile.toolDiscovery().deferredTools()).isEmpty();
    assertThat(profile.allDeclaredTools()).containsExactly("read_file");
  }

  @Test
  @DisplayName("常用工具同时出现在 deferred_tools：常用优先，不重复发送")
  void commonToolWins() {
    Profile profile =
        loader()
            .deriveProfile(
                "ops-agent",
                """
                ---
                name: ops-agent
                provider:
                  name: deepseek
                  model: deepseek-chat
                tools: [read_file, billing_query]
                tool_discovery:
                  enabled: true
                  deferred_tools: [billing_query, crm_lookup]
                ---

                正文。
                """);

    assertThat(profile.toolDiscovery().deferredTools()).containsExactly("crm_lookup");
  }

  private static String markdownWithoutDiscovery() {
    return """
        ---
        name: ops-agent
        provider:
          name: deepseek
          model: deepseek-chat
        tools: [read_file]
        ---

        正文。
        """;
  }

  private static String markdownWithDiscovery(boolean enabled) {
    return """
        ---
        name: ops-agent
        provider:
          name: deepseek
          model: deepseek-chat
        tools: [read_file]
        tool_discovery:
          enabled: %s
          deferred_tools: [billing_query, crm_lookup, billing_query]
        ---

        正文。
        """
        .formatted(enabled);
  }

  @SuppressWarnings("unused")
  private static List<String> unused() {
    return List.of();
  }
}
