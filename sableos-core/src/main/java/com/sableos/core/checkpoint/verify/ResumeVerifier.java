package com.sableos.core.checkpoint.verify;

import com.sableos.core.checkpoint.ResumeContext;

/**
 * 恢复前现场核对端口（058）。
 *
 * <p>057 的 {@code ResumePreflight} 只回答「能不能恢复」，本端口回答「为什么不能、影响了什么、怎么核对」，并给出可复核的逐项明细。
 * 实现必须只读、快速、不抛异常：读不到证据按拦截或跳过处理，绝不把「读不到」当成「没问题」。
 */
public interface ResumeVerifier {

  /**
   * 核对一次恢复。
   *
   * @param context 恢复上下文
   * @return 核对结论（永不为 null）
   */
  ResumeVerdict verify(ResumeContext context);
}
