package com.sableos.persona;

import java.util.List;

/**
 * copy-in 实例化请求。
 *
 * @param agentName 目标 Agent 目录名
 * @param provider 显式 Provider；缺失即拒绝，绝不猜测
 * @param tools 调用方覆写工具列表；null 表示沿用推荐工具
 * @param description 调用方覆写描述；null 表示沿用摘要
 * @param previewOnly true 时只返回合并后的 AGENT.md，不写盘
 */
public record PersonaInstantiateRequest(
    String agentName,
    PersonaProviderSelection provider,
    List<String> tools,
    String description,
    boolean previewOnly) {

  public PersonaInstantiateRequest {
    tools = tools == null ? null : List.copyOf(tools);
  }
}
