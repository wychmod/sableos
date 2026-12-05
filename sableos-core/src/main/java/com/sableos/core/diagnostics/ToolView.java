package com.sableos.core.diagnostics;

/**
 * 声明工具的只读投影（031）。
 *
 * @param name 工具名
 * @param state 实际状态
 * @param ownerServer 归属 MCP 服务名；非 MCP 工具为 {@code null}
 */
public record ToolView(String name, ToolState state, String ownerServer) {}
