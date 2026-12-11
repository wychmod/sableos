package com.sableos.boot.filechange;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.when;

import com.sableos.cli.SableOsRuntime;
import com.sableos.core.agent.AgentService;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.prompt.PromptBuildResult;
import com.sableos.core.prompt.PromptBuilder;
import com.sableos.core.prompt.StaleReadNotice;
import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.provider.ProviderService;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.run.CancellationToken;
import com.sableos.core.session.Session;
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
 * 044 端到端验收：真实装配（真 Sandbox / 真受保护提交器 / 真审计表）下， 「先读文件 → 外部改内容 → 组装 prompt → 旧结果被标历史版本 → 重新读取拿到新内容 →
 * 原 tool_invocations 记录仍可查」。
 *
 * <p>用「{@code a + b} → {@code a - b}」这条待办原文的场景，长度相同、内容不同。
 */
@SpringBootTest(classes = SableOsRuntime.class)
class StaleFileReadEndToEndTest {

  private static final String DB_URL = "jdbc:sqlite:" + tempDbPath();
  private static final String WORKSPACE_DIR = tempWorkspacePath();
  private static final String PROFILE = "coder-stale";

  @DynamicPropertySource
  static void overrideDatasource(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> DB_URL);
    registry.add("workspace.root", () -> WORKSPACE_DIR);
    // read_file 走真沙箱白名单：被测文件必须显式允许
    registry.add("file.allowed_paths[0]", () -> WORKSPACE_DIR);
  }

  private static String tempDbPath() {
    try {
      Path path = Files.createTempFile("sableos-stale-read-e2e-", ".db");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static String tempWorkspacePath() {
    try {
      Path path = Files.createTempDirectory("sableos-stale-read-e2e-ws-");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Autowired private AgentService agentService;
  @Autowired private ProfileRegistry profileRegistry;
  @Autowired private PromptBuilder promptBuilder;
  @Autowired private ToolInvocationRepository toolInvocationRepository;

  @MockitoBean private ProviderService providerService;

  @Test
  @DisplayName("a+b → a-b：第一轮读到的旧内容被标历史版本，重新读取拿到新内容，原审计记录仍可查")
  void staleReadIsMarkedAndRereadGetsFreshContent() throws IOException {
    Path source = Path.of(WORKSPACE_DIR).resolve("calc.txt").toAbsolutePath();
    Files.writeString(source, "return a + b");

    Profile profile =
        new Profile(
            PROFILE,
            null,
            null,
            new Profile.ProviderRef("deepseek", "deepseek-chat", null),
            List.of("read_file"),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            new Profile.Settings(8, 20));
    profileRegistry.register(profile);

    String path = source.toString().replace('\\', '/');
    when(providerService.chatStream(
            anyString(), any(), any(), any(), nullable(CancellationToken.class)))
        .thenReturn(
            new ProviderResponse(
                "",
                List.of(new ToolCallRequest("c1", "read_file", "{\"path\":\"" + path + "\"}")),
                null))
        .thenReturn(new ProviderResponse("现在返回 a + b", List.of(), null));

    Session session = new Session("s-stale", PROFILE, "cli", "u-1");
    String firstReply = agentService.process(session, "这个文件现在返回什么？");
    assertThat(firstReply).isEqualTo("现在返回 a + b");

    // 外部把内容改成 a - b（同长度）
    Files.writeString(source, "return a - b");

    // 组装本轮 prompt：旧结果必须被标「历史版本」，且原文仍在
    PromptBuildResult rebuilt = promptBuilder.buildWithBudget(session, profile);
    String content = rebuilt.request().content();
    assertThat(content).contains(StaleReadNotice.CHANGED_PREFIX);
    assertThat(content).contains("a + b");
    assertThat(content).doesNotContain("sableos:read");

    // 原 tool_invocations 记录仍可查（result_json 是完整原文）
    List<ToolInvocation> rows =
        toolInvocationRepository.findAll().stream()
            .filter(row -> "s-stale".equals(row.getSessionId()))
            .toList();
    assertThat(rows).hasSize(1);
    ToolInvocation row = rows.get(0);
    assertThat(row.getToolName()).isEqualTo("read_file");
    assertThat(row.isSuccess()).isTrue();
    assertThat(row.getToolCallId()).isEqualTo("c1");
    assertThat(row.getResultJson()).contains("a + b").contains("sableos:read");

    // 重新读取拿到新内容
    when(providerService.chatStream(
            anyString(), any(), any(), any(), nullable(CancellationToken.class)))
        .thenReturn(
            new ProviderResponse(
                "",
                List.of(new ToolCallRequest("c2", "read_file", "{\"path\":\"" + path + "\"}")),
                null))
        .thenReturn(new ProviderResponse("现在返回 a - b", List.of(), null));
    String secondReply = agentService.process(session, "现在返回什么？");
    assertThat(secondReply).isEqualTo("现在返回 a - b");

    List<ToolInvocation> afterReread =
        toolInvocationRepository.findAll().stream()
            .filter(row2 -> "s-stale".equals(row2.getSessionId()))
            .toList();
    assertThat(afterReread).hasSize(2);
    assertThat(afterReread.get(1).getResultJson()).contains("a - b");
  }
}
