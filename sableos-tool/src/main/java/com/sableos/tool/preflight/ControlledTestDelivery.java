package com.sableos.tool.preflight;

import com.sableos.core.notify.NotifyChannelStore;
import com.sableos.core.notify.NotifyChannelView;
import com.sableos.core.preflight.PreflightConfig;
import com.sableos.core.preflight.PreflightTestDelivery;
import com.sableos.core.preflight.TestDeliveryStatus;
import com.sableos.tool.notify.NotifyChannelAdapter;
import com.sableos.tool.notify.NotifyTarget;
import com.sableos.tool.sandbox.ActionType;
import com.sableos.tool.sandbox.Sandbox;
import com.sableos.tool.sandbox.SandboxAction;
import com.sableos.tool.sandbox.SandboxViolationException;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * 受控测试投递（030，{@code contracts/preflight-core.md} §3）：把 {@code notify} 的试跑投递限制到部署预设的隔离测试接收器。
 *
 * <p>严格顺序：
 *
 * <ol>
 *   <li>按模型参数里的逻辑渠道名，复用生产 {@link NotifyChannelStore} 解析语义（缺省 / 空白 / {@code default} 取首个，
 *       非空按名查、未命中不回退）；
 *   <li>用「Agent + 逻辑渠道」在部署映射里查隔离目标的别名与地址；未配置即失败，绝不回退到生产地址；
 *   <li>真实地址与生产地址同一 origin（scheme + host + port）一律拒绝——契约要求「地址重合、等价别名或无法确认归属」时不得真实发送；
 *   <li>发送前 {@link Sandbox#enforce(HTTP_REQUEST, testUrl)}，沙箱拒绝则零请求；
 *   <li>最后经 {@link NotifyChannelAdapter#send} 发往测试目标；超时视为结果不确定（{@code UNKNOWN}），不重试。
 * </ol>
 *
 * <p>报告只出现别名与逻辑渠道名；真实地址与凭据不进日志、不进返回值。
 */
public final class ControlledTestDelivery implements PreflightTestDelivery {

  private static final String DEFAULT_CHANNEL = "default";
  private static final String WEBHOOK_TYPE = "webhook";
  private static final String URL_KEY = "url";
  private static final String SCHEME_HTTP = "http";
  private static final String SCHEME_HTTPS = "https";
  private static final int HTTPS_DEFAULT_PORT = 443;
  private static final int HTTP_DEFAULT_PORT = 80;

  private final NotifyChannelStore channelStore;
  private final NotifyChannelAdapter adapter;
  private final Sandbox sandbox;
  private final Supplier<PreflightConfig> configSource;

  /**
   * 构造。
   *
   * @param channelStore 生产渠道注册表（解析语义与 {@code NotifyTools} 完全一致）
   * @param adapter 出站适配器（生产装配为禁用自动重定向的 webhook 适配器）
   * @param sandbox 沙箱（测试目标同样必须过白名单）
   * @param configSource 读取当前生效的试跑配置；每次投递现读，改配置无需重启
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：注册表、适配器、沙箱与配置源都是注入的共享协作者，本类不返回它们、" + "也不暴露其内部配置或地址。撤销条件：新增暴露这些字段的 getter。")
  public ControlledTestDelivery(
      NotifyChannelStore channelStore,
      NotifyChannelAdapter adapter,
      Sandbox sandbox,
      Supplier<PreflightConfig> configSource) {
    this.channelStore = Objects.requireNonNull(channelStore, "channelStore 不能为空");
    this.adapter = adapter;
    this.sandbox = Objects.requireNonNull(sandbox, "sandbox 不能为空");
    this.configSource = configSource;
  }

  @Override
  public TestDeliveryOutcome deliver(DeliveryRequest request) {
    if (request == null) {
      return failed("TEST_TARGET_UNMAPPED");
    }
    PreflightConfig config = configSource == null ? null : configSource.get();
    if (config == null || !config.testDeliveryEnabled()) {
      return failed("TEST_DELIVERY_DISABLED");
    }
    String logicalChannel = channelOrDefault(request.channel());
    NotifyChannelView production = resolveProduction(logicalChannel);
    if (production == null) {
      return failed("PRODUCTION_CHANNEL_UNKNOWN");
    }
    PreflightConfig.TestTarget target =
        targetFor(config.testTargets().get(request.profileName()), logicalChannel);
    if (target == null || target.alias() == null || target.alias().isBlank()) {
      return failed("TEST_TARGET_UNMAPPED");
    }
    String testUrl = target.url();
    if (testUrl == null || testUrl.isBlank()) {
      return failed("TEST_TARGET_INVALID");
    }
    if (overlapsProduction(production.url(), testUrl)) {
      return new TestDeliveryOutcome(
          TestDeliveryStatus.FAILED, target.alias(), "TEST_TARGET_NOT_ISOLATED");
    }
    try {
      sandbox.enforce(new SandboxAction(ActionType.HTTP_REQUEST, testUrl));
    } catch (SandboxViolationException denied) {
      return new TestDeliveryOutcome(
          TestDeliveryStatus.FAILED, target.alias(), "TEST_TARGET_SANDBOX_DENIED");
    }
    if (adapter == null) {
      return new TestDeliveryOutcome(
          TestDeliveryStatus.FAILED, target.alias(), "TEST_DELIVERY_PORT_MISSING");
    }
    try {
      adapter.send(new NotifyTarget(WEBHOOK_TYPE, targetConfig(testUrl)), request.content());
      return new TestDeliveryOutcome(TestDeliveryStatus.DELIVERED, target.alias(), null);
    } catch (RuntimeException failure) {
      if (isTimeout(failure)) {
        return new TestDeliveryOutcome(
            TestDeliveryStatus.UNKNOWN, target.alias(), "TEST_DELIVERY_UNCERTAIN");
      }
      return new TestDeliveryOutcome(
          TestDeliveryStatus.FAILED, target.alias(), "TEST_RECEIVER_UNAVAILABLE");
    }
  }

  /** 生产渠道解析复用 {@code NotifyTools} 的口径：缺省 / 空白 / {@code default} 取注册表首个，非空按名查。 */
  private NotifyChannelView resolveProduction(String channel) {
    if (channel == null || channel.isBlank() || DEFAULT_CHANNEL.equals(channel)) {
      return channelStore.list().stream().findFirst().orElse(null);
    }
    return channelStore.find(channel).orElse(null);
  }

  private static PreflightConfig.TestTarget targetFor(
      List<PreflightConfig.TestTarget> targets, String channel) {
    if (targets == null) {
      return null;
    }
    for (PreflightConfig.TestTarget target : targets) {
      if (target != null && channel.equals(target.channel())) {
        return target;
      }
    }
    return null;
  }

  /**
   * 生产与测试目标是否重合。
   *
   * <p>规范化后比较 scheme / host / port，而不只是字符串相等：同一接收端用不同大小写、尾斜杠或路径别名登记时也必须判为重合并拒绝。
   */
  static boolean overlapsProduction(String productionUrl, String testUrl) {
    Endpoint production = Endpoint.parse(productionUrl);
    Endpoint test = Endpoint.parse(testUrl);
    if (production == null || test == null) {
      return true;
    }
    return production.sameOrigin(test);
  }

  private static boolean isTimeout(Throwable failure) {
    Throwable cursor = failure;
    while (cursor != null) {
      if (cursor instanceof TimeoutException) {
        return true;
      }
      String message = cursor.getMessage();
      if (message != null && message.toLowerCase(Locale.ROOT).contains("timeout")) {
        return true;
      }
      cursor = cursor.getCause();
    }
    return false;
  }

  private static Map<String, String> targetConfig(String testUrl) {
    Map<String, String> config = new LinkedHashMap<>();
    config.put(URL_KEY, testUrl);
    return config;
  }

  private static TestDeliveryOutcome failed(String reason) {
    return new TestDeliveryOutcome(TestDeliveryStatus.FAILED, null, reason);
  }

  private static String channelOrDefault(String channel) {
    return (channel == null || channel.isBlank()) ? DEFAULT_CHANNEL : channel;
  }

  /** 只比较 scheme / host / port；不解析路径，避免把「同主机不同路径」误判为已隔离。 */
  record Endpoint(String scheme, String host, int port) {

    @SuppressFBWarnings(
        value = "IMPROPER_UNICODE",
        justification =
            "确认误报：scheme 与 host 的大小写归一用于同源比较，域名本就不区分大小写；"
                + "Locale.ROOT 已是推荐写法，且 HTTP_DOMAIN 沙箱只接受 ASCII、本类不跟随重定向，"
                + "不存在 Unicode 同形字放行。撤销条件：改为接受非 ASCII 主机或引入 IDN 归一。")
    static Endpoint parse(String raw) {
      if (raw == null || raw.isBlank()) {
        return null;
      }
      try {
        URI uri = new URI(raw.trim());
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (scheme == null || host == null) {
          return null;
        }
        String lowerScheme = scheme.toLowerCase(Locale.ROOT);
        if (!SCHEME_HTTP.equals(lowerScheme) && !SCHEME_HTTPS.equals(lowerScheme)) {
          return null;
        }
        int port = uri.getPort();
        if (port < 0) {
          port = SCHEME_HTTPS.equals(lowerScheme) ? HTTPS_DEFAULT_PORT : HTTP_DEFAULT_PORT;
        }
        return new Endpoint(lowerScheme, host.toLowerCase(Locale.ROOT), port);
      } catch (URISyntaxException invalid) {
        return null;
      }
    }

    boolean sameOrigin(Endpoint other) {
      return other != null
          && scheme.equals(other.scheme)
          && host.equals(other.host)
          && port == other.port;
    }
  }
}
