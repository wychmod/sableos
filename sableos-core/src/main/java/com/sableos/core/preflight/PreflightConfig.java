package com.sableos.core.preflight;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 试跑部署配置的 core 视图（由 boot 从 {@code sableos.preflight.*} 绑定）。
 *
 * @param readAllowlist 允许在试跑中真实执行的只读工具名
 * @param httpGetAllowedUrls 允许 {@code http_get} 访问的受控只读来源（规范化后的完整 URL）
 * @param testDeliveryEnabled 是否允许向隔离测试接收器发送
 * @param testTargets 按 Agent 与逻辑渠道登记的隔离测试目标（真实地址不进入报告）
 * @param revision 生效策略标识
 */
public record PreflightConfig(
    Set<String> readAllowlist,
    Set<String> httpGetAllowedUrls,
    boolean testDeliveryEnabled,
    Map<String, List<TestTarget>> testTargets,
    String revision) {

  /** 一条隔离测试目标映射。 */
  public record TestTarget(String profileName, String channel, String alias, String url) {
    public TestTarget {
      profileName = profileName == null ? "" : profileName;
      channel = channel == null ? "" : channel;
    }
  }

  public PreflightConfig {
    readAllowlist = (readAllowlist == null) ? Set.of() : Set.copyOf(readAllowlist);
    httpGetAllowedUrls = (httpGetAllowedUrls == null) ? Set.of() : Set.copyOf(httpGetAllowedUrls);
    testTargets = (testTargets == null) ? Map.of() : Map.copyOf(testTargets);
    revision = (revision == null || revision.isBlank()) ? "preflight-v1" : revision;
  }

  /** 默认配置：只读白名单为空、测试投递关闭。 */
  public static PreflightConfig defaults() {
    return new PreflightConfig(Set.of(), Set.of(), false, Map.of(), "preflight-v1");
  }
}
