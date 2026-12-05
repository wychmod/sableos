package com.sableos.core.diagnostics;

/**
 * 实际生效 Profile 的只读投影（031）。
 *
 * @param name Agent 名
 * @param source 逻辑来源别名（{@code workspace:agents/<agent>/AGENT.md}）
 * @param definitionState 磁盘主定义与登记对象的对照状态
 * @param bodySource 正文逻辑来源别名
 * @param bodyAvailable 正文可用性；{@code null} 表示无法完成来源检查
 * @param maxIterations 迭代上限
 * @param maxHistoryTurns 历史轮数上限
 */
public record ProfileView(
    String name,
    String source,
    DefinitionState definitionState,
    String bodySource,
    Boolean bodyAvailable,
    int maxIterations,
    int maxHistoryTurns) {}
