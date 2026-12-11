package com.sableos.boot.interaction;

import com.sableos.core.interaction.InteractionPolicy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 022：人机交互等待的配置项。 */
@ConfigurationProperties(prefix = "sableos.interaction")
public class InteractionProperties {

  private Duration defaultWaitTimeout = Duration.ofMinutes(15);
  private Duration maxWaitTimeout = Duration.ofHours(24);
  private List<String> approvalRequiredTools =
      new ArrayList<>(
          List.of(
              "notify",
              "shell",
              "shell_exec",
              "write_file",
              "edit_file",
              "multi_edit",
              "http_post"));
  private List<String> approverRoles = new ArrayList<>(List.of("APPROVER", "ADMIN"));
  private boolean repromptOnTargetDrift = true;

  public Duration getDefaultWaitTimeout() {
    return defaultWaitTimeout;
  }

  public void setDefaultWaitTimeout(Duration defaultWaitTimeout) {
    this.defaultWaitTimeout = defaultWaitTimeout;
  }

  public Duration getMaxWaitTimeout() {
    return maxWaitTimeout;
  }

  public void setMaxWaitTimeout(Duration maxWaitTimeout) {
    this.maxWaitTimeout = maxWaitTimeout;
  }

  public List<String> getApprovalRequiredTools() {
    return List.copyOf(approvalRequiredTools);
  }

  public void setApprovalRequiredTools(List<String> approvalRequiredTools) {
    this.approvalRequiredTools =
        approvalRequiredTools == null ? new ArrayList<>() : new ArrayList<>(approvalRequiredTools);
  }

  public List<String> getApproverRoles() {
    return List.copyOf(approverRoles);
  }

  public void setApproverRoles(List<String> approverRoles) {
    this.approverRoles = approverRoles == null ? new ArrayList<>() : new ArrayList<>(approverRoles);
  }

  /**
   * 配置 → 策略的单一步骤（与 032 {@code ProviderRecoveryProperties.toPolicy()} 同一先例）。
   *
   * <p>抽出来的原因：审批清单的语义（「配置即完整清单」而不是叠加默认值）此前只能靠起整个 Spring 上下文间接验证。
   * 现在绑定与转换各是一步，绑定测试可以只绑属性、只断言转换结果，不必拉起运行时。
   *
   * <p>空清单是合法配置，含义是「没有任何工具需要审批」——不得回落到 {@link InteractionPolicy#defaults()} 的 7 项。
   */
  public InteractionPolicy toPolicy() {
    return new InteractionPolicy(
        new HashSet<>(approvalRequiredTools),
        new HashSet<>(approverRoles),
        repromptOnTargetDrift,
        defaultWaitTimeout,
        maxWaitTimeout);
  }

  public boolean isRepromptOnTargetDrift() {
    return repromptOnTargetDrift;
  }

  public void setRepromptOnTargetDrift(boolean repromptOnTargetDrift) {
    this.repromptOnTargetDrift = repromptOnTargetDrift;
  }
}
