package com.sableos.core.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 024：依赖图三色 DFS 判环与未满足前置提取。 */
class TeamTaskDagValidatorTest {

  private static TeamTaskDependency edge(String from, String to) {
    return new TeamTaskDependency(from, to, "wo", InMemoryTeamTaskStore.at(0));
  }

  @Test
  @DisplayName("无环 DAG 通过，findCycle 返回 null")
  void acyclicGraphPasses() {
    List<TeamTaskDependency> edges = List.of(edge("t3", "t2"), edge("t2", "t1"), edge("t3", "t1"));

    assertThat(TeamTaskDagValidator.findCycle(edges)).isNull();
  }

  @Test
  @DisplayName("两节点环与三节点环都能检出，且返回完整环路径")
  void cyclesAreDetectedWithPath() {
    assertThat(TeamTaskDagValidator.findCycle(List.of(edge("t1", "t2"), edge("t2", "t1"))))
        .isEqualTo("t1 -> t2 -> t1");

    assertThat(
            TeamTaskDagValidator.findCycle(
                List.of(edge("t1", "t2"), edge("t2", "t3"), edge("t3", "t1"))))
        .isEqualTo("t1 -> t2 -> t3 -> t1");
  }

  @Test
  @DisplayName("自环单独由服务层拒绝，判环器对空边集与 null 安全")
  void nullAndEmptyAreSafe() {
    assertThat(TeamTaskDagValidator.findCycle(null)).isNull();
    assertThat(TeamTaskDagValidator.findCycle(List.of())).isNull();
  }

  @Test
  @DisplayName("未满足前置：只列非 COMPLETED 的前置，前置缺失也计入")
  void unmetDependenciesListOnlyIncomplete() {
    TeamTask completed = task("t1", TeamTaskStatus.COMPLETED, "已完成前置");
    TeamTask pending = task("t2", TeamTaskStatus.PENDING, "未完成前置");
    TeamTask blocked = task("t3", TeamTaskStatus.BLOCKED, "被阻塞前置");

    List<TeamTaskReconcileView.UnmetDependency> unmet =
        TeamTaskDagValidator.unmetDependencies(
            List.of("t1", "t2", "t3", "missing"),
            Map.of("t1", completed, "t2", pending, "t3", blocked));

    assertThat(unmet)
        .extracting(TeamTaskReconcileView.UnmetDependency::taskId)
        .containsExactly("t2", "t3", "missing");
    assertThat(unmet.get(0).title()).isEqualTo("未完成前置");
    assertThat(unmet.get(2).status()).isNull();
  }

  @Test
  @DisplayName("全部前置完成时返回空列表；null 入参视为无依赖")
  void allMetReturnsEmpty() {
    TeamTask completed = task("t1", TeamTaskStatus.COMPLETED, "已完成");

    assertThat(TeamTaskDagValidator.unmetDependencies(List.of("t1"), Map.of("t1", completed)))
        .isEmpty();
    assertThat(TeamTaskDagValidator.unmetDependencies(null, Map.of())).isEmpty();
  }

  @Test
  @DisplayName("describe 只点名任务 ID 与状态，不反射前置标题或阻塞原因")
  void describeOmitsCallerWritableContent() {
    String text =
        TeamTaskDagValidator.describe(
            new TeamTaskReconcileView.UnmetDependency(
                "tsk_x", "调用方写的标题", TeamTaskStatus.BLOCKED, "调用方写的原因\r\n注入"));

    assertThat(text).isEqualTo("tsk_x（BLOCKED）");
    assertThat(text).doesNotContain("调用方").doesNotContain("\r").doesNotContain("\n");
  }

  private static TeamTask task(String taskId, TeamTaskStatus status, String title) {
    return new TeamTask(
        taskId,
        "wo",
        TaskScopeType.WORK_ORDER,
        "wo",
        null,
        null,
        title,
        null,
        status,
        null,
        "lead",
        null,
        1L,
        List.of(),
        InMemoryTeamTaskStore.at(0),
        InMemoryTeamTaskStore.at(0),
        null);
  }
}
