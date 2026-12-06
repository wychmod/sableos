package com.sableos.boot.preflight;

import com.sableos.core.preflight.PreflightConfig;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 试跑部署配置（{@code sableos.preflight.*}）。
 *
 * <p>字段与 {@code contracts/preflight-api.md} §3 一一对应；默认全部关闭/为空——不配置时试跑不会真实执行任何读取或投递， 只做模拟与跳过。
 *
 * <p>测试目标映射按 Agent 分组，组内按逻辑渠道匹配；真实地址不会进入报告、日志或审计。
 *
 * @param readAllowlist 允许真实执行的只读工具名
 * @param httpGetAllowedUrls 允许 {@code http_get} 访问的受控只读来源（完整 URL）
 * @param testDeliveryEnabled 是否允许向隔离测试接收器发送
 * @param testTargets 按 Agent 分组的隔离测试目标
 * @param revision 生效策略标识（默认 {@code preflight-v1}）
 */
@ConfigurationProperties(prefix = "sableos.preflight")
public record PreflightBootProperties(
    List<String> readAllowlist,
    List<String> httpGetAllowedUrls,
    boolean testDeliveryEnabled,
    Map<String, List<TestTarget>> testTargets,
    String revision) {

  /** 一条隔离测试目标映射。 */
  public record TestTarget(String profileName, String channel, String alias, String url) {}

  public PreflightBootProperties {
    readAllowlist = readAllowlist == null ? List.of() : List.copyOf(readAllowlist);
    httpGetAllowedUrls = httpGetAllowedUrls == null ? List.of() : List.copyOf(httpGetAllowedUrls);
    testTargets = testTargets == null ? Map.of() : Map.copyOf(testTargets);
    revision = (revision == null || revision.isBlank()) ? "preflight-v1" : revision;
  }

  /** 折叠为 core 的不可变配置快照。 */
  public PreflightConfig toConfig() {
    Map<String, List<PreflightConfig.TestTarget>> targets = new LinkedHashMap<>();
    for (Map.Entry<String, List<TestTarget>> entry : testTargets.entrySet()) {
      List<PreflightConfig.TestTarget> mapped = new ArrayList<>();
      if (entry.getValue() != null) {
        for (TestTarget target : entry.getValue()) {
          if (target == null || target.channel() == null) {
            continue;
          }
          mapped.add(
              new PreflightConfig.TestTarget(
                  entry.getKey(), target.channel(), target.alias(), target.url()));
        }
      }
      targets.put(entry.getKey(), List.copyOf(mapped));
    }
    Set<String> allowlist = new LinkedHashSet<>();
    for (String name : readAllowlist) {
      if (name != null && !name.isBlank()) {
        allowlist.add(name.trim());
      }
    }
    Set<String> urls = new LinkedHashSet<>();
    for (String url : httpGetAllowedUrls) {
      if (url != null && !url.isBlank()) {
        urls.add(url.trim());
      }
    }
    return new PreflightConfig(allowlist, urls, testDeliveryEnabled, targets, revision);
  }
}
