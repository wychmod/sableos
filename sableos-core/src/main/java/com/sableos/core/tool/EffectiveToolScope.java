package com.sableos.core.tool;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 当前运行的有效工具范围（021）：每次组装提示词与每次执行前实时求值，不做长驻缓存。
 *
 * <p>集合保持插入顺序（提示词里工具定义的顺序要稳定，020 prompt cache 与 TC-021-02 都依赖它）。
 *
 * @param profileName 所属 Agent
 * @param discoveryEnabled 是否启用按需发现
 * @param eagerExecutableTools 常用直发且可执行的工具
 * @param deferredExecutableTools 延迟目录中已获准且可执行的工具
 * @param allDirectExecutableTools 当前运行全部可直接执行的工具
 */
@edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
    value = "EI_EXPOSE_REP",
    justification =
        "确认误报：三个 Set 字段在紧凑构造器里已折成 Collections.unmodifiableSet(LinkedHashSet) 的不可变副本，"
            + "返回访问器不会暴露任何可变内部表示；保序不可变副本是提示词工具顺序稳定的需要。"
            + "撤销条件：去掉构造器中的 unmodifiableSet 包装。")
public record EffectiveToolScope(
    String profileName,
    boolean discoveryEnabled,
    Set<String> eagerExecutableTools,
    Set<String> deferredExecutableTools,
    Set<String> allDirectExecutableTools) {

  public EffectiveToolScope {
    eagerExecutableTools = ordered(eagerExecutableTools);
    deferredExecutableTools = ordered(deferredExecutableTools);
    allDirectExecutableTools = ordered(allDirectExecutableTools);
  }

  /** 保序不可变副本：Set.copyOf 不保证迭代顺序，工具定义顺序会抖动。 */
  private static Set<String> ordered(Set<String> values) {
    return (values == null) ? Set.of() : Collections.unmodifiableSet(new LinkedHashSet<>(values));
  }
}
