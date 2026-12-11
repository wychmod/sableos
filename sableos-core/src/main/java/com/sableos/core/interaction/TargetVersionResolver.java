package com.sableos.core.interaction;

import java.util.Optional;

/** 按工具名与入参实时解析实际目标与配置/资源版本。 */
public interface TargetVersionResolver {

  /** 是否负责该工具名；兜底解析器返回 false，由组合器统一兜底。 */
  boolean supports(String toolName);

  /** 解析审批绑定的目标（022 口径）。 */
  Optional<ResolvedTarget> resolve(String toolName, String rawArgumentsJson);

  /**
   * 042：一次解析出「绑定目标 + 展示预览」。
   *
   * <p>默认实现只给目标、不给预览——参数类工具（HTTP / Shell / 通知）没有行级 diff 概念， 只有文件类写工具覆盖本方法，用同一次文件读取把两件事一起算出来。
   *
   * <p><b>方向必须是「默认 → 调 resolve()」</b>：反过来让 {@code resolve()} 默认转调本方法，会静默改变所有既有 实现的语义（只实现 {@code
   * resolve()} 的解析器会突然返回空目标），040 的 15 条审批用例就是这么一片红的。
   */
  default Optional<ApprovalResolution> resolveForApproval(
      String toolName, String rawArgumentsJson) {
    return resolve(toolName, rawArgumentsJson).map(target -> new ApprovalResolution(target, null));
  }
}
