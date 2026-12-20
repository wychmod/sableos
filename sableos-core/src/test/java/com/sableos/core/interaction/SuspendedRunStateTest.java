package com.sableos.core.interaction;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.tool.ToolGrant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 挂起授权快照回归：未设置显式运行授权覆盖时不得退化为空授权，显式收窄 / 撤权则必须原样保留。 */
class SuspendedRunStateTest {

  private final ObjectMapper mapper = new ObjectMapper();

  @Test
  @DisplayName("未设置显式运行授权覆盖时快照为 null，且序列化往返后仍为 null")
  void nullGrantSnapshotsAsNullAndRoundTrips() throws Exception {
    assertThat(SuspendedRunState.snapshot(null)).isNull();

    SuspendedRunState state =
        new SuspendedRunState(
            SuspendedRunState.CURRENT_SCHEMA_VERSION,
            1,
            10,
            true,
            List.of(),
            0,
            List.of(),
            "req-1",
            3L,
            60_000L,
            120L,
            1_000L,
            SuspendedRunState.snapshot(null));

    String json = mapper.writeValueAsString(state);
    SuspendedRunState restored = mapper.readValue(json, SuspendedRunState.class);

    assertThat(restored.toolGrant()).isNull();
  }

  @Test
  @DisplayName("显式运行授权覆盖在快照与序列化往返后保留全部四个集合")
  void explicitGrantIsPreservedAcrossRoundTrip() throws Exception {
    ToolGrant explicit =
        new ToolGrant(
            Set.of("read_file", "write_file"),
            Set.of("grep"),
            Set.of("edit_file"),
            Set.of("write_file"));

    SuspendedRunState state =
        new SuspendedRunState(
            SuspendedRunState.CURRENT_SCHEMA_VERSION,
            2,
            10,
            true,
            List.of(),
            0,
            List.of(),
            "req-2",
            4L,
            60_000L,
            250L,
            2_000L,
            SuspendedRunState.snapshot(explicit));

    String json = mapper.writeValueAsString(state);
    SuspendedRunState restored = mapper.readValue(json, SuspendedRunState.class);

    assertThat(restored.toolGrant()).isNotNull();
    assertThat(restored.toolGrant().toGrant()).isEqualTo(explicit);
  }
}
