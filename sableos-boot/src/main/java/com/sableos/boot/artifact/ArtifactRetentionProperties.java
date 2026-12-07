package com.sableos.boot.artifact;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 临时产物保留期配置（034 / 契约 §3）。
 *
 * <p>三类保留期各自独立，起算点都是产物发布时刻；{@code sableos.artifacts.workspace-key} 留空时由工作区根推导，HTTP 请求不能提供该值。 非正
 * Duration 在启动期快速失败。
 */
@ConfigurationProperties(prefix = "sableos.artifacts")
public record ArtifactRetentionProperties(@DefaultValue Retention retention, String workspaceKey) {

  public ArtifactRetentionProperties {
    if (retention == null) {
      retention = new Retention(Duration.ofDays(7), Duration.ofDays(30), Duration.ofDays(7));
    }
  }

  /** 三类保留期。 */
  public record Retention(
      @DefaultValue("7d") Duration toolResultCache,
      @DefaultValue("30d") Duration taskSnapshot,
      @DefaultValue("7d") Duration preflightArtifact) {

    public Retention {
      requirePositive("tool-result-cache", toolResultCache);
      requirePositive("task-snapshot", taskSnapshot);
      requirePositive("preflight-artifact", preflightArtifact);
    }

    private static void requirePositive(String key, Duration value) {
      if (value == null || value.isZero() || value.isNegative()) {
        throw new IllegalArgumentException("sableos.artifacts.retention." + key + " 必须是正时长");
      }
    }
  }
}
