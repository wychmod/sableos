package com.sableos.tool.notify;

import com.sableos.core.hook.HookNotifyDispatcher;
import com.sableos.core.notify.NotifyChannelStore;
import com.sableos.core.notify.NotifyChannelView;
import com.sableos.tool.sandbox.ActionType;
import com.sableos.tool.sandbox.Sandbox;
import com.sableos.tool.sandbox.SandboxAction;
import com.sableos.tool.sandbox.SandboxViolationException;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 生命周期 Hook 外发适配（029）：把 {@link HookNotifyDispatcher} 接到既有的通知渠道注册表与沙箱防线。
 *
 * <p>严格顺序（契约 {@code contracts/hooks-core.md} §2.3）：
 *
 * <ol>
 *   <li>现查 {@link NotifyChannelStore#find(String)}；不存在抛 {@link IllegalArgumentException}；
 *   <li>先 {@link Sandbox#enforce(SandboxAction)}（{@link ActionType#HTTP_REQUEST} + 渠道 url）；命中违规包装为
 *       {@link HookSandboxViolationException}，零网络请求；
 *   <li>最后 {@link NotifyChannelAdapter#send(NotifyTarget, String)}。
 * </ol>
 *
 * <p>本类不直接发 HTTP，也不记录渠道配置或消息正文。
 */
public final class SandboxCheckedHookNotifyDispatcher implements HookNotifyDispatcher {

  private static final String URL_KEY = "url";

  private final NotifyChannelStore channelStore;
  private final NotifyChannelAdapter adapter;
  private final Sandbox sandbox;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：注册表、适配器与沙箱都是注入的共享协作者，本类不返回它们、也不暴露其内部配置。" + "撤销条件：新增暴露这些字段的 getter 或 public 字段。")
  public SandboxCheckedHookNotifyDispatcher(
      NotifyChannelStore channelStore, NotifyChannelAdapter adapter, Sandbox sandbox) {
    this.channelStore = Objects.requireNonNull(channelStore, "channelStore 不能为空");
    this.adapter = adapter;
    this.sandbox = Objects.requireNonNull(sandbox, "sandbox 不能为空");
  }

  @Override
  public void dispatch(String channelName, String sanitizedMessage) {
    if (channelName == null || channelName.isBlank()) {
      throw new IllegalArgumentException("通知渠道名不能为空");
    }
    NotifyChannelView channel =
        channelStore
            .find(channelName)
            .orElseThrow(() -> new IllegalArgumentException("通知渠道不存在: " + channelName));
    enforceSandbox(channelName, channel.url());
    if (adapter == null) {
      throw new IllegalStateException("未配置通知适配器，无法外发: " + channelName);
    }
    adapter.send(toTarget(channel), sanitizedMessage);
  }

  private void enforceSandbox(String channelName, String url) {
    try {
      sandbox.enforce(new SandboxAction(ActionType.HTTP_REQUEST, url));
    } catch (SandboxViolationException denied) {
      throw new HookNotifyDispatcher.HookSandboxViolationException(
          "外发目标未通过沙箱白名单: " + channelName, denied);
    }
  }

  private static NotifyTarget toTarget(NotifyChannelView channel) {
    Map<String, String> config = new LinkedHashMap<>(channel.config());
    // url 是 webhook 的权威地址；覆盖写入 config，复用既有 WebhookNotifyAdapter。
    config.put(URL_KEY, channel.url());
    return new NotifyTarget(channel.type(), config);
  }
}
