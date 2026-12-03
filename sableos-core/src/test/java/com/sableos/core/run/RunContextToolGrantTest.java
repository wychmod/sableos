package com.sableos.core.run;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileContext;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 021：RunContext 授权收窄在未初始化时也必须生效（不许静默放宽）。 */
class RunContextToolGrantTest {

  @AfterEach
  void clearContexts() {
    ProfileContext.clear();
    RunContext.open(null).close();
  }

  @Test
  @DisplayName("未显式初始化时，收窄以 Profile 派生授权为基线")
  void narrowInitializesFromProfileWhenUnset() {
    ProfileContext.set(profile());
    RunContext context = new RunContext("run-1", null, "s-1", "cli", null, null, null, null);

    try (RunContext.Scope ignored = RunContext.open(context)) {
      var narrowed = context.narrowToolGrant(grant -> grant.narrowDirect(Set.of("t_a")));

      assertThat(narrowed.directTools()).containsExactly("t_a");
      assertThat(context.toolGrant()).isEqualTo(narrowed);
    }
  }

  @Test
  @DisplayName("无 Profile 时收窄为空白授权（fail-closed）")
  void narrowWithoutProfileFailsClosed() {
    RunContext context = new RunContext("run-2", null, "s-2", "cli", null, null, null, null);

    try (RunContext.Scope ignored = RunContext.open(context)) {
      var narrowed = context.narrowToolGrant(grant -> grant.narrowDirect(Set.of("t_a")));

      assertThat(narrowed.directTools()).isEmpty();
    }
  }

  private static Profile profile() {
    return new Profile(
        "ops",
        null,
        null,
        new Profile.ProviderRef("deepseek", "deepseek-chat", null),
        List.of("t_a", "t_b"),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(null, null));
  }
}
