package com.sableos.memory;

import com.sableos.core.memory.MemoryEntryRecord;
import com.sableos.core.memory.MemoryFactMetadata;
import com.sableos.core.memory.MemoryFactScope;
import com.sableos.core.memory.MemoryReconciliationProbe;
import java.time.Instant;
import java.util.List;

/**
 * 长期记忆的可插拔后端接口。
 *
 * <p>除 {@code Mem0MemoryStore} 的已知例外（见下）外，所有实现必须共同遵守四条行为契约：
 *
 * <ol>
 *   <li>不缓存：每次重新读文件 / 查库 / 调 API；
 *   <li>核心记忆区永不被截断，截断只作用于归档区；
 *   <li>写 core 还是 archival 由调用方显式 {@code scope} 指定，系统不猜测；
 *   <li>{@code recallByKeyword} 只搜归档区。
 * </ol>
 *
 * <p><b>Mem0 档已知例外</b>：{@code Mem0MemoryStore} 的 {@code load} 不在客户端做归档截断， {@code recallByKeyword}
 * 只把关键词转发给 Mem0 语义搜索、不按 {@code metadata.scope} 过滤，结果可能包含核心记忆。 因此 {@code load} 的“归档区经截断”与契约四在 Mem0
 * 档尚未兑现（核心区不截断这一点仍然成立）， 切换 Mem0 前须知晓；详见该类 Javadoc。
 *
 * <p>长期记忆按 {@code profileName} 隔离，不同 Profile 的记忆互不干扰。
 *
 * <p>027 起追加四个 {@code default} 扩展方法承载来源 / 时效 / 作废 / 关联键元信息与对账探针：既有三个方法的签名与行为 100% 不变，
 * 未重写扩展方法的测试替身自动退化为「无元信息、不可回查」，既有单测零改动。
 */
public interface LongTermMemoryStore {

  /** 追加一条记忆到指定 Profile 的指定作用域。 */
  void append(String content, MemoryScope scope, String profileName);

  /**
   * 返回指定 Profile 的核心记忆区全量 + 归档记忆区（经截断后）的内容。
   *
   * <p>Mem0 档当前不做客户端截断，归档区返回量取决于 Mem0 服务端（见类注释）。
   */
  String load(String profileName);

  /**
   * 按关键词检索指定 Profile 的归档记忆区。
   *
   * <p>匹配规则由后端实现决定（Markdown 为大小写敏感的子串匹配、SQLite 为 LIKE、Mem0 为语义检索）； Mem0 档当前不保证只返回归档记忆（见类注释）。
   */
  List<String> recallByKeyword(String keyword, String profileName);

  /**
   * 027：带完整元信息与 {@code correlationId} 追加记忆，返回后端分配 / 派生的条目 ID。
   *
   * <p>默认实现退化为无元信息追加并返回 {@code null}；三档真实后端全部重写。
   */
  default String appendWithMetadata(
      String content, MemoryScope scope, String profileName, MemoryFactMetadata metadata) {
    append(content, scope, profileName);
    return null;
  }

  /** 027：读取指定 Agent 的结构化记忆条目；默认返回空列表供旧测试替身兼容。 */
  default List<MemoryEntryRecord> loadEntries(String profileName, boolean includeInvalidated) {
    return List.of();
  }

  /**
   * 027：按 {@code correlationId} 回查后端是否已真实持久化该候选写入。
   *
   * <p>默认保守返回 {@link MemoryReconciliationProbe.ProbeResult#indeterminate}：无法证明「不存在」时绝不触发安全重试。
   */
  default MemoryReconciliationProbe.ProbeResult probeByCorrelationId(
      String profileName, MemoryScope scope, String correlationId) {
    return MemoryReconciliationProbe.ProbeResult.indeterminate("当前存储后端未实现 correlationId 回查探针");
  }

  /** 027：授权作废目标 Agent 下的指定条目（仅允许影响 {@code profileName} 匹配项）；返回是否实际作废。 */
  default boolean invalidateEntry(
      String profileName, String entryId, String operatorId, Instant invalidatedAt) {
    return false;
  }

  /** 027：把 core 侧作用域转换为后端枚举。 */
  static MemoryScope toScope(MemoryFactScope scope) {
    return scope == MemoryFactScope.CORE ? MemoryScope.CORE : MemoryScope.ARCHIVAL;
  }
}
