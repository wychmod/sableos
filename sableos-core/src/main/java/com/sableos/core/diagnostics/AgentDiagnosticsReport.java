package com.sableos.core.diagnostics;

import java.time.Instant;
import java.util.List;

/**
 * 单 Agent 的只读诊断报告（031）。
 *
 * <p>一次请求投影一份不可变报告；{@code observedAt} 在组装完成时按服务端 UTC 取值。 所有列表保持稳定顺序，空列表输出为空数组。
 *
 * @param agentName 已登记的 Agent 名
 * @param observedAt 本次报告的观察时间
 * @param profile 实际生效的 Profile 投影
 * @param provider 模型提供方投影
 * @param tools 声明工具的实际状态
 * @param skills 当前 Agent 的 Skill 绑定状态
 * @param mcpServers 与当前 Agent 相关的 MCP 服务状态
 */
public record AgentDiagnosticsReport(
    String agentName,
    Instant observedAt,
    ProfileView profile,
    ProviderView provider,
    List<ToolView> tools,
    List<SkillView> skills,
    List<McpView> mcpServers) {

  public AgentDiagnosticsReport {
    tools = (tools == null) ? List.of() : List.copyOf(tools);
    skills = (skills == null) ? List.of() : List.copyOf(skills);
    mcpServers = (mcpServers == null) ? List.of() : List.copyOf(mcpServers);
  }
}
