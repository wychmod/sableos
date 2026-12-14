package com.sableos.core.checkpoint.verify;

/**
 * 一项独立的现场核对（058）。
 *
 * <p>每项检查只回答一个问题，因此可以单独构造与断言；实现必须<b>只读、快速、不抛异常</b>：读不到证据按拦截或跳过处理， 绝不把「读不到」当成「没问题」。
 *
 * <p>入参是已经采集好的事实快照而不是恢复上下文：端口读取集中在 {@link ResumeFactsCollector}，判定侧因此可以纯内存单测。
 */
public interface VerificationChecker {

  /** 检查名（固定短语，用于展示与测试定位）。 */
  String name();

  /**
   * 执行检查。
   *
   * @param facts 已采集的现场事实
   * @return 检查结论
   */
  CheckOutcome check(VerificationFacts facts);
}
