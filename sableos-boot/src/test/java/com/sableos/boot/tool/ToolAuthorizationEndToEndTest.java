package com.sableos.boot.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.sableos.cli.SableOsRuntime;
import com.sableos.core.agent.AgentService;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.provider.ProviderService;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.run.CancellationToken;
import com.sableos.storage.ToolInvocation;
import com.sableos.storage.ToolInvocationRepository;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * 021 TC-021-01：真实装配下的授权交集——模型请求一个 Profile 未声明的工具时，工具零执行、 审计以 {@code execution_mode=DENIED}
 * 落库并带精确原因码。
 */
@SpringBootTest(classes = SableOsRuntime.class)
class ToolAuthorizationEndToEndTest {

  private static final String DB_URL = "jdbc:sqlite:" + tempDbPath();
  private static final String WORKSPACE_DIR = tempWorkspacePath();

  @DynamicPropertySource
  static void overrideDatasource(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> DB_URL);
    registry.add("workspace.root", () -> WORKSPACE_DIR);
  }

  private static String tempDbPath() {
    try {
      Path path = Files.createTempFile("sableos-tool-authz-e2e-", ".db");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static String tempWorkspacePath() {
    try {
      Path path = Files.createTempDirectory("sableos-tool-authz-e2e-ws-");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Autowired private AgentService agentService;
  @Autowired private ProfileRegistry profileRegistry;
  @Autowired private ToolInvocationRepository toolInvocationRepository;

  @MockitoBean private ProviderService providerService;

  @Test
  @DisplayName("未声明工具被拒：零副作用，DENIED 审计带 PROFILE_NOT_DECLARED")
  void undeclaredToolDeniedWithAudit() {
    Profile profile =
        new Profile(
            "ops-authz",
            null,
            null,
            new Profile.ProviderRef("deepseek", "deepseek-chat", null),
            List.of("read_file"),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            new Profile.Settings(5, 20));
    profileRegistry.register(profile);
    when(providerService.chatStream(
            anyString(), any(), any(), any(), nullable(CancellationToken.class)))
        .thenReturn(
            new ProviderResponse("", List.of(new ToolCallRequest("c1", "shell", "{}")), null))
        .thenReturn(new ProviderResponse("已拒绝", List.of(), null));

    com.sableos.core.session.Session session =
        new com.sableos.core.session.Session("s-authz", "ops-authz", "cli", "u-1");
    String reply = agentService.process(session, "删库");

    assertThat(reply).isEqualTo("已拒绝");
    List<ToolInvocation> rows =
        toolInvocationRepository.findAll().stream()
            .filter(row -> "s-authz".equals(row.getSessionId()))
            .toList();
    assertThat(rows).hasSize(1);
    ToolInvocation row = rows.get(0);
    assertThat(row.getToolName()).isEqualTo("shell");
    assertThat(row.isSuccess()).isFalse();
    assertThat(row.getExecutionMode()).isEqualTo("DENIED");
    assertThat(row.getErrorMessage()).contains("PROFILE_NOT_DECLARED");
    // 无 018 运行上下文时 run_id 为 null，但 tool_call_id 与 execution_mode 仍必须落库（021 十参契约）
    assertThat(row.getToolCallId()).isEqualTo("c1");
    // 两轮模型调用：第一轮请求工具、第二轮在拒绝结果上收尾
    verify(providerService, org.mockito.Mockito.times(2))
        .chatStream(anyString(), any(), any(), any(), nullable(CancellationToken.class));
  }
}
