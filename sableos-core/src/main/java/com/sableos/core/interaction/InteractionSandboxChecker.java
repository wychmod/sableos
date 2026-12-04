package com.sableos.core.interaction;

/** 批准动作写入 DISPATCHING 之前的沙箱预检。 */
public interface InteractionSandboxChecker {

  /** 违反当前白名单时抛异常，确保外发零次且不进入 UNKNOWN。 */
  void verifyBeforeDispatch(
      String toolName, String rawArgumentsJson, ResolvedTarget resolvedTarget);
}
