package com.sableos.core.checkpoint.verify;

import java.util.List;

/**
 * 沙箱白名单对「恢复后要不要再碰这些目标」的判定（058）。
 *
 * <p>核心不能依赖 {@code sableos-tool}，因此把 {@code Sandbox.enforce} 收在一个窄端口后面，由装配层用真实沙箱实现。
 * 目标来自快照里<b>已最小化</b>的参数摘要（只保留路径 / 可执行文件 / URL），因此这里拿不到正文，也不需要正文。
 *
 * <p>实现必须只读：只做判定，不创建、不写入、不发送。拿不准（缺少目标）时返回 {@code true}——核对只在这里收紧， 缺证据的严格判定交给调用方按「无法确认」处理。
 */
public interface ResumeTargetGuard {

  /**
   * 文件写入目标是否仍在沙箱白名单内。
   *
   * @param path 快照记录的路径（可空）
   * @return 允许返回 true
   */
  default boolean allowsFileWrite(String path) {
    return true;
  }

  /**
   * 命令与参数是否仍在沙箱白名单与参数策略内。
   *
   * @param executable 可执行文件（可空）
   * @param arguments argv（可空）
   * @return 允许返回 true
   */
  default boolean allowsShell(String executable, List<String> arguments) {
    return true;
  }

  /**
   * HTTP 目标是否仍在沙箱白名单内。
   *
   * @param url URL（可空）
   * @return 允许返回 true
   */
  default boolean allowsHttp(String url) {
    return true;
  }

  /** 全部放行的默认实例（轻量上下文与单测用）。 */
  ResumeTargetGuard ALLOW_ALL = new ResumeTargetGuard() {};
}
