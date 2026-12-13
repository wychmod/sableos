package com.sableos.core.eval;

import com.sableos.core.session.Session;

/**
 * 单题模型执行端口（059 FR-002 / 宪法原则 II）。
 *
 * <p>评测<b>不另造 ReAct</b>：生产实现只是把 {@code AgentService.process} 包一层，循环、工具执行、审计全部走既有链路。
 * 抽出这个端口是为了让「同一题的执行」可被测试替换成脚本化响应，而默认实现始终是真实链路。
 *
 * <p>实现必须运行在调用线程（评测已在该线程安装了 {@code RunContext} / {@code TaskWorkspaceContext}）， 不得另起线程、不得改写当前上下文。
 */
@FunctionalInterface
public interface EvalAgentInvoker {

  /**
   * 在已安装运行上下文的当前线程上处理一条题面。
   *
   * @param session 本题独立临时会话（{@code profileName()} 是派生出的评测 Profile 名）
   * @param prompt 已做占位符替换的题面
   * @return 模型最终答复（可为空串）
   */
  String process(Session session, String prompt);
}
