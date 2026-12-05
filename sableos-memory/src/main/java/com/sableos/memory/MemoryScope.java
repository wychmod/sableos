package com.sableos.memory;

import com.sableos.core.memory.MemoryFactScope;

/**
 * 长期记忆的作用域：核心记忆始终完整拼进上下文，归档记忆可被截断和检索。
 *
 * <p>Agent 通过 {@code save_memory} 的 {@code scope} 参数显式指定；系统不猜测。
 *
 * <p>027 起增加与 core 侧 {@link MemoryFactScope} 的互转；枚举值不变，既有测试零影响。
 */
public enum MemoryScope {
  CORE,
  ARCHIVAL;

  /** 转换为 core 侧作用域（027）。 */
  public MemoryFactScope toFactScope() {
    return this == CORE ? MemoryFactScope.CORE : MemoryFactScope.ARCHIVAL;
  }

  /** 由 core 侧作用域转换。 */
  public static MemoryScope fromFactScope(MemoryFactScope scope) {
    return scope == MemoryFactScope.CORE ? CORE : ARCHIVAL;
  }
}
