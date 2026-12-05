package com.sableos.core.memory;

/**
 * core 侧长期记忆作用域（027）。
 *
 * <p>与 {@code sableos-memory} 既有的 {@code com.sableos.memory.MemoryScope} 枚举值一一对应，但定义在 core： {@code
 * ArchitectureTest} 禁止 core 反向依赖 memory，而 {@code sableos-web} 也不依赖 memory，必须经 core 契约消费审核服务。
 */
public enum MemoryFactScope {
  /** 核心记忆：永不截断；已过期时保留原文并显式标注失效。 */
  CORE,
  /** 归档记忆：可截断、可检索；过期或作废后一律不注入当前任务。 */
  ARCHIVAL
}
