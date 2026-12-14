package com.sableos.core.eval;

/**
 * 一次评测运行的环境指纹（059 FR-008 / FR-015）。
 *
 * <p>对照报告只比较 {@code suiteVersion} 与 {@code model}（题库版本与模型）——这两者不同，汇总数字就不可比。 其余字段是**证据**：记录当时用的
 * provider、提示词指纹与工具配置指纹，便于事后回答「当时到底跑的是什么」。
 *
 * @param provider provider 名（来自 Agent 的 {@code provider.name}）
 * @param model 模型名
 * @param promptFingerprint 提示词指纹（system prompt + 题面的 SHA-256 前缀）
 * @param toolConfigFingerprint 工具配置指纹（允许工具集的规范化 SHA-256 前缀）
 * @param agent Agent 名
 */
public record EvalEnvironment(
    String provider,
    String model,
    String promptFingerprint,
    String toolConfigFingerprint,
    String agent) {

  public EvalEnvironment {
    provider = provider == null ? "" : provider;
    model = model == null ? "" : model;
    promptFingerprint = promptFingerprint == null ? "" : promptFingerprint;
    toolConfigFingerprint = toolConfigFingerprint == null ? "" : toolConfigFingerprint;
    agent = agent == null ? "" : agent;
  }
}
