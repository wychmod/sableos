package com.sableos.core.preflight;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.tool.SideEffectClass;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 试跑默认策略（D-02）：真实动作只能由「基础授权 + 只读白名单 + 受控来源」的交集产生。
 *
 * <p>固定判定：显式跳过清单 → 只读 → 外发通知 → 写入 → 未知。只读工具必须命中 {@code read-allowlist}；{@code http_get} 另需命中受控来源，非
 * GET、带用户信息或非 http/https 一律拒绝。写入与未知类别跳过，外发通知在测试投递开启时交给工具执行隔离投递，否则模拟。
 */
public final class DefaultPreflightPolicy implements PreflightPolicy {

  private static final String TOOL_ASK_USER = "ask_user";
  private static final String TOOL_DELEGATE_TASK = "delegate_task";
  private static final String TOOL_QUERY_WORK_ORDER = "query_work_order";
  private static final String TOOL_SAVE_MEMORY = "save_memory";

  /** 交互、委派与显式长期记忆写入在试跑中一律跳过。 */
  private static final Set<String> ALWAYS_SKIPPED =
      Set.of(TOOL_ASK_USER, TOOL_DELEGATE_TASK, TOOL_QUERY_WORK_ORDER, TOOL_SAVE_MEMORY);

  private static final String TOOL_NOTIFY = "notify";
  private static final String TOOL_HTTP_GET = "http_get";
  private static final String FIELD_CHANNEL = "channel";
  private static final String FIELD_URL = "url";

  private static final String REASON_SKIPPED_WRITE = "WRITE_TOOL_SKIPPED";
  private static final String REASON_SKIPPED_UNKNOWN = "UNKNOWN_TOOL_SKIPPED";
  private static final String REASON_SKIPPED_INTERACTION = "INTERACTION_SKIPPED";
  private static final String REASON_SKIPPED_DELEGATION = "DELEGATION_SKIPPED";
  private static final String REASON_SKIPPED_MEMORY = "MEMORY_WRITE_SKIPPED";
  private static final String REASON_SIMULATED_NOTIFY = "TEST_DELIVERY_DISABLED";
  private static final String REASON_READ_NOT_ALLOWED = "READ_NOT_ALLOWLISTED";
  private static final String REASON_HTTP_TARGET_DENIED = "HTTP_TARGET_NOT_ALLOWED";

  private static final String SCHEME_HTTP = "http";
  private static final String SCHEME_HTTPS = "https";
  private static final String PATH_SEPARATOR = "/";
  private static final String URL_SCHEME_SEPARATOR = "://";
  private static final String QUERY_SEPARATOR = "?";
  private static final String EMPTY = "";

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final PreflightConfig config;

  public DefaultPreflightPolicy(PreflightConfig config) {
    this.config = config == null ? PreflightConfig.defaults() : config;
  }

  @Override
  public String revision() {
    return config.revision();
  }

  @Override
  public PreflightDecision decide(PreflightToolContext context) {
    if (context == null || context.toolName() == null || context.toolName().isBlank()) {
      return PreflightDecision.denied("UNKNOWN_TOOL");
    }
    String toolName = context.toolName();
    if (ALWAYS_SKIPPED.contains(toolName)) {
      return PreflightDecision.skipped(skippedReason(toolName));
    }
    SideEffectClass sideEffect = context.sideEffectClass();
    if (sideEffect == SideEffectClass.READ_ONLY) {
      return decideRead(toolName, context.argumentsJson());
    }
    if (sideEffect == SideEffectClass.EXTERNAL_NOTIFY) {
      return decideNotify(toolName);
    }
    if (sideEffect == SideEffectClass.WRITE) {
      return PreflightDecision.skipped(REASON_SKIPPED_WRITE);
    }
    return PreflightDecision.skipped(REASON_SKIPPED_UNKNOWN);
  }

  @Override
  public String targetAlias(String profileName, String channel) {
    if (profileName == null || channel == null) {
      return null;
    }
    List<PreflightConfig.TestTarget> targets = config.testTargets().get(profileName);
    if (targets == null) {
      return null;
    }
    for (PreflightConfig.TestTarget target : targets) {
      if (channel.equals(target.channel()) && target.alias() != null) {
        return target.alias();
      }
    }
    return null;
  }

  private static String skippedReason(String toolName) {
    if (TOOL_SAVE_MEMORY.equals(toolName)) {
      return REASON_SKIPPED_MEMORY;
    }
    if (TOOL_DELEGATE_TASK.equals(toolName) || TOOL_QUERY_WORK_ORDER.equals(toolName)) {
      return REASON_SKIPPED_DELEGATION;
    }
    return REASON_SKIPPED_INTERACTION;
  }

  private PreflightDecision decideRead(String toolName, String argumentsJson) {
    if (TOOL_HTTP_GET.equals(toolName)) {
      String url = text(argumentsJson, FIELD_URL);
      return httpTargetAllowed(url)
          ? PreflightDecision.real()
          : PreflightDecision.skipped(REASON_HTTP_TARGET_DENIED);
    }
    return config.readAllowlist().contains(toolName)
        ? PreflightDecision.real()
        : PreflightDecision.skipped(REASON_READ_NOT_ALLOWED);
  }

  private PreflightDecision decideNotify(String toolName) {
    if (!TOOL_NOTIFY.equals(toolName)) {
      // 外发类别里只认识 notify；其他外发工具无法确认测试接收器，按未知保守跳过。
      return PreflightDecision.skipped(REASON_SKIPPED_UNKNOWN);
    }
    return config.testDeliveryEnabled()
        ? PreflightDecision.real()
        : PreflightDecision.simulated(REASON_SIMULATED_NOTIFY);
  }

  /** 只允许规范化后精确命中的受控 GET 来源；非绝对地址、非 http/https 或带用户信息一律不通过。 */
  private boolean httpTargetAllowed(String url) {
    String normalized = normalizeUrl(url);
    if (normalized == null) {
      return false;
    }
    for (String allowed : config.httpGetAllowedUrls()) {
      String candidate = normalizeUrl(allowed);
      if (candidate != null && candidate.equals(normalized)) {
        return true;
      }
    }
    return false;
  }

  /**
   * 规范化受控 HTTP 目标。
   *
   * <p>{@code IMPROPER_UNICODE} 属确认误报：{@link URI#getScheme()} 与 {@link URI#getHost()} 按 RFC 3986
   * 只返回 ASCII（非 ASCII 主机名直接返回 {@code null}，本方法随即拒绝），大小写归一不承担任何授权判定——授权是「规范化结果
   * 精确等于部署白名单」的字符串比较。撤销条件：改为支持 IDN 或在此做权限判定。
   */
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "IMPROPER_UNICODE",
      justification =
          "确认误报：scheme / host 来自 URI 且只可能是 ASCII，非 ASCII 主机名已被 getHost()==null 拒绝；"
              + "大小写归一后仍需与部署白名单精确相等，不构成授权绕过。撤销条件：改为支持 IDN。")
  private static String normalizeUrl(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    try {
      URI uri = new URI(raw.trim());
      String scheme = uri.getScheme();
      if (scheme == null || uri.getHost() == null) {
        return null;
      }
      String lower = scheme.toLowerCase(Locale.ROOT);
      if (!SCHEME_HTTP.equals(lower) && !SCHEME_HTTPS.equals(lower)) {
        return null;
      }
      if (uri.getUserInfo() != null) {
        return null;
      }
      String path = uri.getRawPath() == null ? EMPTY : uri.getRawPath();
      while (path.endsWith(PATH_SEPARATOR)) {
        path = path.substring(0, path.length() - 1);
      }
      String query = uri.getRawQuery() == null ? EMPTY : QUERY_SEPARATOR + uri.getRawQuery();
      return lower + URL_SCHEME_SEPARATOR + uri.getHost().toLowerCase(Locale.ROOT) + path + query;
    } catch (URISyntaxException invalid) {
      return null;
    }
  }

  private static String text(String argumentsJson, String field) {
    if (argumentsJson == null || argumentsJson.isBlank()) {
      return null;
    }
    try {
      JsonNode node = MAPPER.readTree(argumentsJson);
      JsonNode value = node.path(field);
      return value.isTextual() ? value.asText() : null;
    } catch (JsonProcessingException ignored) {
      return null;
    }
  }
}
