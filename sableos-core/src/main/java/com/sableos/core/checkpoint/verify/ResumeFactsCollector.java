package com.sableos.core.checkpoint.verify;

import com.sableos.core.checkpoint.ResumeContext;

/** 采集现场核对所需事实的端口（058）：把端口读取与判定分开，判定侧才能纯内存单测。 */
public interface ResumeFactsCollector {

  /**
   * 采集一次核对所需的事实。
   *
   * @param context 恢复上下文
   * @return 事实快照；缺失的端口以「未解析」标记如实暴露，不抛异常
   */
  VerificationFacts collect(ResumeContext context);
}
