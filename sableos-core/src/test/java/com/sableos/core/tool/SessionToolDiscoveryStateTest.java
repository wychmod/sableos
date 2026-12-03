package com.sableos.core.tool;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 021：发现状态的单会话容量、进程级会话桶上限与归档回收。 */
class SessionToolDiscoveryStateTest {

  private final SessionToolDiscoveryState state = new SessionToolDiscoveryState();

  @Test
  @DisplayName("单会话只保留上限内的工具名")
  void perSessionCapacityIsBounded() {
    List<String> names =
        java.util.stream.IntStream.range(
                0, SessionToolDiscoveryState.MAX_DISCOVERED_PER_SESSION + 20)
            .mapToObj(index -> "tool-" + index)
            .toList();

    state.markDiscovered("s-1", names);

    assertThat(state.discoveredTools("s-1"))
        .hasSize(SessionToolDiscoveryState.MAX_DISCOVERED_PER_SESSION);
  }

  @Test
  @DisplayName("会话桶总数超过上限时淘汰旧桶，内存不无界增长")
  void sessionBucketsAreBounded() {
    for (int i = 0; i <= SessionToolDiscoveryState.MAX_SESSIONS; i++) {
      state.markDiscovered("s-" + i, List.of("tool"));
    }

    assertThat(state.activeSessionCount())
        .isLessThanOrEqualTo(SessionToolDiscoveryState.MAX_SESSIONS);
  }

  @Test
  @DisplayName("归档回收后该会话发现记录消失")
  void clearRemovesSessionState() {
    state.markDiscovered("s-1", List.of("tool"));

    state.clear("s-1");

    assertThat(state.discoveredTools("s-1")).isEmpty();
    assertThat(state.activeSessionCount()).isZero();
  }
}
