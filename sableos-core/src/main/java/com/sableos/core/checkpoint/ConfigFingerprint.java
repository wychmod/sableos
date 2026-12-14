package com.sableos.core.checkpoint;

import com.sableos.core.memory.MemoryExtractionConfig;
import com.sableos.core.profile.Profile;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Agent 与模型配置的规范化指纹（058）。
 *
 * <p><b>为什么是规范化而不是序列化整个对象</b>：直接对 {@code toString()} 取哈希会被字段顺序、集合迭代顺序与空值写法绑架，
 * 同一份配置重启后得到不同指纹，核对就变成随机误报。这里只取「换了它就会改变运行行为」的字段，按固定顺序、长度前缀拼串，再 取 SHA-256；集合先排序。
 *
 * <p><b>不落任何敏感原文</b>：{@code provider} 只留 name / model / temperature，Agent 主提示词只留摘要，工具与渠道只留名字。
 * 指纹本身就是摘要，快照里不会因此多存一份配置正文。
 */
public final class ConfigFingerprint {

  /** 规范化格式版本：将来加字段时改它，旧指纹自然不相等，核对侧会要求重新确认。 */
  static final String FORMAT_VERSION = "cfg-v1";

  /** 无配置时的稳定指纹（null Profile 不应出现，返回空串让调用方按「无从比较」处理）。 */
  public static final String UNKNOWN = "";

  private ConfigFingerprint() {}

  /**
   * 计算配置指纹。
   *
   * @param profile 当前 Agent 配置；null 时返回 {@link #UNKNOWN}
   * @return 64 位小写十六进制，或 {@link #UNKNOWN}
   */
  public static String of(Profile profile) {
    if (profile == null) {
      return UNKNOWN;
    }
    StringBuilder canonical = new StringBuilder(512);
    field(canonical, FORMAT_VERSION);
    field(canonical, profile.name());
    Profile.Identity identity = profile.identity();
    field(canonical, identity == null ? null : identity.agentName());
    // 主提示词可能很长，只留摘要：改一个字也要能被发现，但不把正文再存一份。
    field(canonical, identity == null ? null : sha256(identity.prompt()));
    Profile.ProviderRef provider = profile.provider();
    field(canonical, provider == null ? null : provider.name());
    field(canonical, provider == null ? null : provider.model());
    field(
        canonical,
        provider == null || provider.temperature() == null
            ? null
            : provider.temperature().toString());
    list(canonical, profile.tools());
    list(canonical, profile.mcpServers());
    list(canonical, profile.channels());
    list(canonical, profile.bootstrap());
    Profile.Settings settings = profile.settings();
    field(canonical, settings == null ? null : String.valueOf(settings.maxIterations()));
    field(canonical, settings == null ? null : String.valueOf(settings.maxHistoryTurns()));
    Profile.ToolDiscoveryConfig discovery = profile.toolDiscovery();
    field(canonical, discovery == null ? null : String.valueOf(discovery.enabled()));
    list(canonical, discovery == null ? List.of() : discovery.deferredTools());
    Profile.DelegationConfig delegation = profile.delegation();
    field(canonical, delegation == null ? null : String.valueOf(delegation.enabled()));
    field(canonical, delegation == null ? null : String.valueOf(delegation.allowInteraction()));
    set(canonical, delegation == null ? Set.of() : delegation.delegatableTools());
    MemoryExtractionConfig memory = profile.memoryExtraction();
    field(canonical, memory == null ? null : String.valueOf(memory.enabled()));
    Profile.RepeatedFailureConfig repeated = profile.repeatedFailure();
    field(canonical, repeated == null ? null : String.valueOf(repeated.enabled()));
    field(canonical, repeated == null ? null : String.valueOf(repeated.threshold()));
    return sha256(canonical.toString());
  }

  /**
   * 规范化 SHA-256。
   *
   * @param value 原文；null 时返回 null
   * @return 64 位小写十六进制或 null
   */
  public static String sha256(String value) {
    if (value == null) {
      return null;
    }
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return java.util.HexFormat.of()
          .formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException("SHA-256 不可用", impossible);
    }
  }

  /** 长度前缀写入一个字段（null 与空串区分，避免拼接歧义）。 */
  private static void field(StringBuilder out, String value) {
    if (value == null) {
      out.append("-1:");
    } else {
      out.append(value.length()).append(':').append(value);
    }
    out.append('|');
  }

  /** 按给定顺序写入列表。 */
  private static void list(StringBuilder out, List<String> values) {
    if (values == null) {
      field(out, null);
      return;
    }
    for (String value : values) {
      field(out, value);
    }
  }

  /** 先排序再写入集合：集合迭代顺序不稳定，不排序会让同一份配置得出不同指纹。 */
  private static void set(StringBuilder out, Set<String> values) {
    if (values == null) {
      field(out, null);
      return;
    }
    for (String value : new TreeSet<>(values)) {
      field(out, value);
    }
  }
}
