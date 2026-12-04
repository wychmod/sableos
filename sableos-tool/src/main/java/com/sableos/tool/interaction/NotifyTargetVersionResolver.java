package com.sableos.tool.interaction;

import com.fasterxml.jackson.databind.JsonNode;
import com.sableos.core.interaction.ResolvedTarget;
import com.sableos.core.interaction.TargetVersionResolver;
import com.sableos.core.notify.NotifyChannelStore;
import com.sableos.core.notify.NotifyChannelView;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Optional;

/** notify 工具的目标版本：解析后的实际渠道 URL + 渠道配置哈希。 */
@SuppressFBWarnings(
    value = "EI_EXPOSE_REP2",
    justification = "确认误报：NotifyChannelStore 是注入的共享协作者，本类不返回它、也不暴露其内部集合。")
public final class NotifyTargetVersionResolver implements TargetVersionResolver {

  private static final String DEFAULT_CHANNEL = "default";

  private final NotifyChannelStore channelStore;

  public NotifyTargetVersionResolver(NotifyChannelStore channelStore) {
    this.channelStore = channelStore;
  }

  @Override
  public boolean supports(String toolName) {
    return "notify".equals(toolName);
  }

  @Override
  public Optional<ResolvedTarget> resolve(String toolName, String rawArgumentsJson) {
    JsonNode args = TargetResolverSupport.parse(rawArgumentsJson);
    String channel = TargetResolverSupport.text(args, "channel");
    Optional<NotifyChannelView> view = resolveChannel(channel);
    String resolved = view.map(NotifyChannelView::url).orElse("未登记渠道");
    String version =
        view.map(
                value ->
                    "notify:"
                        + TargetResolverSupport.hash(
                            value.name()
                                + "|"
                                + value.type()
                                + "|"
                                + value.url()
                                + "|"
                                + value.config()))
            .orElse("notify:unresolved");
    String summary =
        view.map(value -> value.name() + " → " + TargetResolverSupport.stripQuery(value.url()))
            .orElse("渠道：" + (channel == null ? DEFAULT_CHANNEL : channel) + "（未登记）");
    return Optional.of(
        new ResolvedTarget(
            toolName,
            channel == null || channel.isBlank() ? DEFAULT_CHANNEL : channel,
            resolved,
            version,
            TargetResolverSupport.paramsHash(toolName, rawArgumentsJson),
            summary,
            true));
  }

  private Optional<NotifyChannelView> resolveChannel(String channel) {
    if (channel == null || channel.isBlank() || DEFAULT_CHANNEL.equals(channel)) {
      return channelStore.list().stream().findFirst();
    }
    return channelStore.find(channel);
  }
}
