package com.sableos.core.interaction;

import java.util.Objects;

/** 审批绑定的实际目标、版本指纹、规范化参数哈希与无密摘要。 */
public record ResolvedTarget(
    String toolName,
    String logicalTarget,
    String resolvedTarget,
    String targetVersion,
    String paramsHash,
    String paramsSummary,
    boolean redacted) {

  public ResolvedTarget {
    Objects.requireNonNull(toolName, "toolName 不能为空");
    Objects.requireNonNull(resolvedTarget, "resolvedTarget 不能为空");
    Objects.requireNonNull(targetVersion, "targetVersion 不能为空");
    Objects.requireNonNull(paramsHash, "paramsHash 不能为空");
    Objects.requireNonNull(paramsSummary, "paramsSummary 不能为空");
  }
}
