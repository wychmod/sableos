package com.sableos.boot.interaction;

import java.time.Duration;
import java.util.ArrayList;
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

  public boolean isRepromptOnTargetDrift() {
    return repromptOnTargetDrift;
  }

  public void setRepromptOnTargetDrift(boolean repromptOnTargetDrift) {
    this.repromptOnTargetDrift = repromptOnTargetDrift;
  }
}
