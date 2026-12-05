package com.sableos.core.task;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 依赖图校验器（024）：三色 DFS 判环 + 未满足前置提取。
 *
 * <p>复杂度 {@code O(V + E)}；单个协作范围的任务规模在数个到数百个之间，亚毫秒级完成，并能输出精确环路径供排障。 本类无可变状态，线程安全。
 */
public final class TeamTaskDagValidator {

  private TeamTaskDagValidator() {}

  /**
   * 校验候选依赖图无环。
   *
   * @param edges 当前范围内的全部依赖边（可含本次候选变更）
   * @return 首个检测到的环路径（形如 {@code t1 -> t2 -> t1}）；无环时返回 {@code null}
   */
  public static String findCycle(List<TeamTaskDependency> edges) {
    Map<String, List<String>> adjacency = adjacencyOf(edges);
    Set<String> gray = new LinkedHashSet<>();
    Set<String> black = new LinkedHashSet<>();
    List<String> path = new ArrayList<>();
    for (String node : adjacency.keySet()) {
      if (black.contains(node)) {
        continue;
      }
      String cycle = visit(node, adjacency, gray, black, path);
      if (cycle != null) {
        return cycle;
      }
    }
    return null;
  }

  private static String visit(
      String node,
      Map<String, List<String>> adjacency,
      Set<String> gray,
      Set<String> black,
      List<String> path) {
    gray.add(node);
    path.add(node);
    for (String target : adjacency.getOrDefault(node, List.of())) {
      if (gray.contains(target)) {
        return cyclePath(path, target);
      }
      if (!black.contains(target)) {
        String cycle = visit(target, adjacency, gray, black, path);
        if (cycle != null) {
          return cycle;
        }
      }
    }
    path.remove(path.size() - 1);
    gray.remove(node);
    black.add(node);
    return null;
  }

  private static String cyclePath(List<String> path, String target) {
    int from = path.indexOf(target);
    List<String> cycle = new ArrayList<>(path.subList(Math.max(from, 0), path.size()));
    cycle.add(target);
    return String.join(" -> ", cycle);
  }

  private static Map<String, List<String>> adjacencyOf(List<TeamTaskDependency> edges) {
    Map<String, List<String>> adjacency = new LinkedHashMap<>();
    if (edges == null) {
      return adjacency;
    }
    for (TeamTaskDependency edge : edges) {
      adjacency
          .computeIfAbsent(edge.taskId(), key -> new ArrayList<>())
          .add(edge.dependsOnTaskId());
      adjacency.computeIfAbsent(edge.dependsOnTaskId(), key -> new ArrayList<>());
    }
    return adjacency;
  }

  /**
   * 提取未满足的前置依赖：状态不是 {@link TeamTaskStatus#COMPLETED} 的前置任务。
   *
   * @param dependsOnTaskIds 本任务的前置任务 ID 列表
   * @param scopeTasks 范围内的全部任务（按 taskId 索引）
   * @return 未满足前置列表（按 {@code dependsOnTaskIds} 顺序）；全部满足时为空
   */
  public static List<TeamTaskReconcileView.UnmetDependency> unmetDependencies(
      List<String> dependsOnTaskIds, Map<String, TeamTask> scopeTasks) {
    List<TeamTaskReconcileView.UnmetDependency> unmet = new ArrayList<>();
    if (dependsOnTaskIds == null) {
      return List.copyOf(unmet);
    }
    for (String dependencyId : dependsOnTaskIds) {
      TeamTask dependency = scopeTasks.get(dependencyId);
      if (dependency == null) {
        unmet.add(new TeamTaskReconcileView.UnmetDependency(dependencyId, null, null, "前置任务不存在"));
        continue;
      }
      if (dependency.status() != TeamTaskStatus.COMPLETED) {
        unmet.add(
            new TeamTaskReconcileView.UnmetDependency(
                dependency.taskId(),
                dependency.title(),
                dependency.status(),
                dependency.blockedReason()));
      }
    }
    return Collections.unmodifiableList(unmet);
  }

  /**
   * 把未满足前置渲染成可读描述：点名任务 ID 与当前状态。
   *
   * <p>刻意<b>不含</b>前置任务的标题与阻塞原因——那些是可被调用方写入的内容，不得反射进异常消息（零信息泄露 + 防 CRLF 注入）。
   */
  public static String describe(TeamTaskReconcileView.UnmetDependency unmet) {
    String status = unmet.status() == null ? "MISSING" : unmet.status().name();
    return unmet.taskId() + "（" + status + "）";
  }
}
