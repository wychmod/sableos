package com.sableos.core.interaction;

import java.util.Optional;

/** 按工具名与入参实时解析实际目标与配置/资源版本。 */
public interface TargetVersionResolver {

  /** 是否负责该工具名；兜底解析器返回 false，由组合器统一兜底。 */
  boolean supports(String toolName);

  Optional<ResolvedTarget> resolve(String toolName, String rawArgumentsJson);
}
