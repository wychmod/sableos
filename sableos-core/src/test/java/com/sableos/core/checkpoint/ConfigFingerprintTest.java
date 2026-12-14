package com.sableos.core.checkpoint;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileContext;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.session.Session;
import com.sableos.core.tool.ToolExecutionAttributes;
import com.sableos.core.tool.ToolResult;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 058：配置指纹的稳定性、敏感性与写入快照的接线。 */
class ConfigFingerprintTest {

  private static final String RUN_ID = "run_058";
  private static final String SESSION_ID = "cli:alice:default";
  private static final Instant NOW = Instant.parse("2026-12-13T10:00:00Z");

  @AfterEach
  void clear() {
    ProfileContext.clear();
  }

  @Test
  @DisplayName("同一份配置算两次得到同一指纹（不依赖集合迭代顺序）")
  void stable() {
    assertThat(ConfigFingerprint.of(profile("你是助手。")))
        .isEqualTo(ConfigFingerprint.of(profile("你是助手。")));
  }

  @Test
  @DisplayName("系统提示词或模型换了，指纹就变")
  void sensitiveToBehaviourChangingFields() {
    String base = ConfigFingerprint.of(profile("你是助手。"));

    assertThat(ConfigFingerprint.of(profile("换了一句话"))).isNotEqualTo(base);
    assertThat(
            ConfigFingerprint.of(
                new Profile(
                    "default",
                    "默认 Agent",
                    new Profile.Identity("default", "你是助手。"),
                    new Profile.ProviderRef("mock", "big-window", null),
                    List.of("read_file"),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    new Profile.Settings(10, 20))))
        .isNotEqualTo(base);
  }

  @Test
  @DisplayName("没有配置时返回空串（核对侧按「无从比较」跳过，而不是判为变化）")
  void nullProfileIsUnknown() {
    assertThat(ConfigFingerprint.of(null)).isEmpty();
  }

  @Test
  @DisplayName("工具边界写的快照带上当前配置指纹")
  void snapshotCarriesFingerprint() {
    InMemoryRunCheckpointStore store = new InMemoryRunCheckpointStore();
    RunCheckpointService service =
        new RunCheckpointService(
            store,
            null,
            null,
            new SensitiveDataSanitizer(List.of()),
            Clock.fixed(NOW, ZoneOffset.UTC),
            null);
    Session session = new Session(SESSION_ID, "default", "cli", "alice");
    session.appendUserMessage("读文件");

    ProfileContext.set(profile("你是助手。"));
    try {
      service.preTool(session, RUN_ID, "call-r1", "read_file", "{\"path\":\"a.txt\"}", readOnly());
      service.postToolResult(
          session, RUN_ID, "call-r1", "read_file", ToolResult.success("内容"), readOnly());
    } finally {
      ProfileContext.clear();
    }

    CheckpointPayload payload =
        CheckpointPayloadCodec.decode(service.latest(RUN_ID).orElseThrow().payloadJson());
    assertThat(payload.configFingerprint()).isEqualTo(ConfigFingerprint.of(profile("你是助手。")));
    assertThat(payload.schemaVersion()).isEqualTo(CheckpointPayload.CURRENT_SCHEMA_VERSION);
  }

  @Test
  @DisplayName("没有配置上下文时快照仍可写，指纹留空（旧快照形态）")
  void snapshotWithoutContextLeavesFingerprintEmpty() {
    InMemoryRunCheckpointStore store = new InMemoryRunCheckpointStore();
    RunCheckpointService service =
        new RunCheckpointService(
            store,
            null,
            null,
            new SensitiveDataSanitizer(List.of()),
            Clock.fixed(NOW, ZoneOffset.UTC),
            null);
    Session session = new Session(SESSION_ID, "default", "cli", "alice");
    session.appendUserMessage("读文件");

    service.taskStarted(RUN_ID, SESSION_ID, session, 30_000L);

    CheckpointPayload payload =
        CheckpointPayloadCodec.decode(service.latest(RUN_ID).orElseThrow().payloadJson());
    assertThat(payload.configFingerprint()).isNullOrEmpty();
  }

  private static ToolExecutionAttributes readOnly() {
    return ToolExecutionAttributes.READ_ONLY_SERIAL;
  }

  private static Profile profile(String prompt) {
    return new Profile(
        "default",
        "默认 Agent",
        new Profile.Identity("default", prompt),
        new Profile.ProviderRef("mock", "small-window", 0.2d),
        List.of("write_file", "read_file", "shell"),
        List.of("mcp-a"),
        List.of(),
        List.of(),
        List.of("BOOTSTRAP.md"),
        new Profile.Settings(10, 20),
        new Profile.ToolDiscoveryConfig(true, List.of("web_fetch")),
        new Profile.DelegationConfig(true, 3, true, Set.of("read_file"), List.of()),
        null,
        Profile.RepeatedFailureConfig.DISABLED);
  }
}
