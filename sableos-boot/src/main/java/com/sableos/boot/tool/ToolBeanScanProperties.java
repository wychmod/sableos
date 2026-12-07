package com.sableos.boot.tool;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 业务 {@code @Tool} Bean 自动发现的配置（{@code sableos.tools.bean-scan.*}）。
 *
 * <p>默认<b>全关</b>：{@code enabled=false} 时零扫描；即使 {@code enabled=true}，{@code base-packages} 为空列表
 * 也等于不扫（{@code base-packages} 是唯一的范围来源，不做全容器扫描）。两项默认值合起来保证既有部署的可见工具集与顺序
 * 完全不变——业务方必须显式写包前缀，扫描结果才会出现在注册表里。
 *
 * <p>为什么用包前缀而不是「排除名单」：内置工具都是 {@code ToolConfiguration} 里 {@code new} 出来的、不在容器里，天然隔离； 但 {@code
 * memoryTools} / {@code skillTools} 是既有 Bean，只要有人把扫描范围写成 {@code com.sableos} 就会被扫到。
 * 包前缀让「扫哪些包」成为显式的运维意图，比逐个排除更不容易漏。
 */
@ConfigurationProperties(prefix = "sableos.tools.bean-scan")
public class ToolBeanScanProperties {

  /** 是否启用扫描；默认关闭。 */
  private boolean enabled;

  /** 扫描的包前缀（含子包）；空列表 = 不扫描任何包。 */
  private List<String> basePackages = new ArrayList<>();

  public boolean isEnabled() {
    return enabled;
  }

  public void setEnabled(boolean enabled) {
    this.enabled = enabled;
  }

  public List<String> getBasePackages() {
    return Collections.unmodifiableList(new ArrayList<>(basePackages));
  }

  public void setBasePackages(List<String> basePackages) {
    this.basePackages = basePackages == null ? new ArrayList<>() : new ArrayList<>(basePackages);
  }
}
