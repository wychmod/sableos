package com.sableos.core.tool;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 单会话的按需工具发现状态（021）：仅控制「模型下一轮能看到哪些已授权延迟工具的定义」。
 *
 * <p>安全不变量：<b>不赋予任何执行权</b>——执行期仍由 {@link ToolAuthorizationService#authorizeExecution} 实时求交，已发现但被撤权
 * / 下线的工具照样拒绝。状态按 {@code sessionId} 强隔离，同一 Profile 的多个会话互不可见。
 *
 * <p>并发：全部基于 {@code ConcurrentHashMap}，无 {@code synchronized}（JDK 21 虚拟线程约束）。
 */
public final class SessionToolDiscoveryState {

  /** 单会话最多记录的工具名数量，防止长期运行无界增长。 */
  public static final int MAX_DISCOVERED_PER_SESSION = 256;

  /** 进程内最多保留的会话桶数量；超出后按任意顺序淘汰，防止多会话长期运行无界增长。 */
  public static final int MAX_SESSIONS = 10_000;

  private final ConcurrentHashMap<String, Set<String>> discoveredBySession =
      new ConcurrentHashMap<>();

  /** 该会话已发现工具名的不可变快照；未知会话返回空集。 */
  public Set<String> discoveredTools(String sessionId) {
    Set<String> names = discoveredBySession.get(sessionId);
    return (names == null) ? Set.of() : Set.copyOf(names);
  }

  /** 仅向该会话追加工具名，返回本次新增集合；对其它会话零影响。 */
  public Set<String> markDiscovered(String sessionId, Collection<String> toolNames) {
    if (sessionId == null || sessionId.isBlank() || toolNames == null || toolNames.isEmpty()) {
      return Set.of();
    }
    if (!discoveredBySession.containsKey(sessionId)) {
      evictIfAtCapacity();
    }
    Set<String> target =
        discoveredBySession.computeIfAbsent(sessionId, key -> ConcurrentHashMap.newKeySet());
    Set<String> added = new LinkedHashSet<>();
    for (String name : toolNames) {
      if (name == null || name.isBlank()) {
        continue;
      }
      if (target.size() >= MAX_DISCOVERED_PER_SESSION) {
        break;
      }
      if (target.add(name)) {
        added.add(name);
      }
    }
    return added;
  }

  /** 会话归档 / 重置时回收，防止内存条目无界增长。 */
  public void clear(String sessionId) {
    if (sessionId != null) {
      discoveredBySession.remove(sessionId);
    }
  }

  /** 会话桶达到上限时淘汰任意一个；仅做内存保护，不承诺 LRU 顺序。 */
  private void evictIfAtCapacity() {
    if (discoveredBySession.size() < MAX_SESSIONS) {
      return;
    }
    var sessions = discoveredBySession.keySet().iterator();
    if (sessions.hasNext()) {
      discoveredBySession.remove(sessions.next());
    }
  }

  /** 当前有发现记录的会话数（诊断 / 测试观测用）。 */
  public int activeSessionCount() {
    return discoveredBySession.size();
  }
}
