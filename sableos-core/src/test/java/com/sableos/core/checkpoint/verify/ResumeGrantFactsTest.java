package com.sableos.core.checkpoint.verify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.sableos.core.checkpoint.CheckpointKind;
import com.sableos.core.checkpoint.CheckpointPayload;
import com.sableos.core.checkpoint.CheckpointPayloadCodec;
import com.sableos.core.checkpoint.CheckpointStatus;
import com.sableos.core.checkpoint.ResumeContext;
import com.sableos.core.checkpoint.ResumeState;
import com.sableos.core.checkpoint.RunCheckpoint;
import com.sableos.core.checkpoint.ToolActionOutcome;
import com.sableos.core.checkpoint.ToolActionSideEffect;
import com.sableos.core.checkpoint.ToolActionState;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.run.RunStore;
import com.sableos.core.tool.ToolAuthorizationService;
import com.sableos.core.tool.ToolDenialReason;
import com.sableos.core.tool.ToolGrant;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 058：恢复核对与执行必须沿用快照里的原运行授权，而不是 Profile 全量。 */
class ResumeGrantFactsTest {

  private static final String RUN_ID = "run-grant";
  private static final String SESSION_ID = "sess-grant";
  private static final String AGENT = "agent";
  private static final Instant NOW = Instant.parse("2026-12-14T00:00:00Z");

  @Test
  @DisplayName("旧 Profile 仍声明写工具，但原运行窄授权没有它：核对按原授权拦下")
  void preflightUsesOriginalPayloadGrant() {
    Profile profile =
        new Profile(
            AGENT,
            null,
            null,
            null,
            List.of("read_file", "write_file"),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            null);
    ToolGrant original = new ToolGrant(Set.of("read_file"), Set.of(), Set.of(), Set.of());
    CheckpointPayload payload =
        new CheckpointPayload(
            CheckpointPayload.CURRENT_SCHEMA_VERSION,
            null,
            1,
            0,
            "[]",
            false,
            List.of(),
            List.of(),
            List.of(),
            List.of(
                new ToolActionState(
                    "call-w",
                    "write_file",
                    ToolActionSideEffect.FILE_WRITE,
                    ToolActionOutcome.UNKNOWN)),
            30_000L,
            null,
            null,
            false,
            null,
            original);
    ResumeContext context =
        new ResumeContext(
            RUN_ID,
            SESSION_ID,
            AGENT,
            new RunCheckpoint(
                "ckp-1",
                RUN_ID,
                SESSION_ID,
                1L,
                CheckpointKind.PRE_TOOL,
                CheckpointStatus.RUNNING,
                null,
                CheckpointPayloadCodec.encode(payload),
                NOW),
            ResumeState.UNKNOWN,
            payload,
            List.of());
    RunStore runStore = mock(RunStore.class);
    ProfileRegistry profiles = mock(ProfileRegistry.class);
    when(runStore.findById(RUN_ID)).thenReturn(Optional.of(record()));
    when(profiles.get(AGENT)).thenReturn(profile);
    DefaultResumeFactsCollector collector =
        new DefaultResumeFactsCollector(runStore, null, profiles, null, null, null, null);
    ToolAuthorizationService authorization = mock(ToolAuthorizationService.class);
    when(authorization.authorizeExecution(profile, original, "write_file"))
        .thenReturn(
            com.sableos.core.tool.ToolAuthorizationDecision.deny(
                ToolDenialReason.RUN_GRANT_DENIED, "[DENIED:RUN_GRANT_DENIED] write_file"));

    VerificationFacts facts = collector.collect(context);
    CheckOutcome outcome =
        new PermissionChecker(authorization, ResumeTargetGuard.ALLOW_ALL).check(facts);

    assertThat(facts.grant()).isEqualTo(original);
    assertThat(outcome.passed()).isFalse();
    assertThat(outcome.blockage().reasonCode()).isEqualTo(ResumeReasonCodes.PERMISSION_REVOKED);
    verify(authorization).authorizeExecution(profile, original, "write_file");
  }

  @Test
  @DisplayName("旧快照没有运行授权：事实按当前 Profile 派生，保持兼容而不是伪造窄授权")
  void legacyPayloadWithoutGrantFallsBackToProfile() {
    Profile profile =
        new Profile(
            AGENT,
            null,
            null,
            null,
            List.of("read_file", "write_file"),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            null);
    CheckpointPayload payload =
        new CheckpointPayload(
            2, null, 1, 0, "[]", false, List.of(), List.of(), List.of(), List.of(), 30_000L, null,
            null, false, null);
    ResumeContext context =
        new ResumeContext(
            RUN_ID,
            SESSION_ID,
            AGENT,
            new RunCheckpoint(
                "ckp-legacy",
                RUN_ID,
                SESSION_ID,
                1L,
                CheckpointKind.PRE_TOOL,
                CheckpointStatus.RUNNING,
                null,
                CheckpointPayloadCodec.encode(payload),
                NOW),
            ResumeState.UNKNOWN,
            payload,
            List.of());
    RunStore runStore = mock(RunStore.class);
    ProfileRegistry profiles = mock(ProfileRegistry.class);
    when(runStore.findById(RUN_ID)).thenReturn(Optional.of(record()));
    when(profiles.get(AGENT)).thenReturn(profile);
    DefaultResumeFactsCollector collector =
        new DefaultResumeFactsCollector(runStore, null, profiles, null, null, null, null);

    VerificationFacts facts = collector.collect(context);

    assertThat(facts.grant()).isEqualTo(ToolGrant.fromProfile(profile));
    assertThat(facts.grant().directTools()).containsExactlyInAnyOrder("read_file", "write_file");
  }

  private static RunRecord record() {
    return new RunRecord(
        RUN_ID,
        SESSION_ID,
        null,
        AGENT,
        "cli_resume",
        RunMode.NORMAL,
        "alice",
        "trace",
        RunStatus.FAILED,
        "INTERRUPTED",
        "进程重启",
        false,
        0L,
        NOW,
        NOW,
        NOW.plusSeconds(60),
        NOW,
        NOW);
  }
}
