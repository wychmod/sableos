package com.sableos.boot;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.cli.SableOsRuntime;
import com.sableos.core.run.MutableClock;
import com.sableos.core.run.RunCoordinator;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunStatus;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 排队计入受理时限。用可推进时钟，不真等 60 秒。 */
@Tag("integration")
@SpringBootTest(classes = {SableOsRuntime.class, RunDeadlineIT.ClockConfig.class})
class RunDeadlineIT {

  private static final MutableClock CLOCK = new MutableClock(Instant.parse("2026-12-03T00:00:00Z"));
  private static final Path WORKSPACE = temp();

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("workspace.root", WORKSPACE::toString);
  }

  @Test
  void queuedTimeIsIncludedInTheOriginalDeadline(
      @org.springframework.beans.factory.annotation.Autowired RunCoordinator coordinator) {
    CLOCK.set(Instant.parse("2026-12-03T00:00:00Z"));
    String runId =
        coordinator.accept(
            new RunCoordinator.Request(
                "session",
                "agent",
                "web_stream",
                RunMode.NORMAL,
                "user-a",
                "trace",
                Duration.ofSeconds(60),
                null));
    coordinator.publishAccepted(runId);
    CLOCK.advance(Duration.ofSeconds(60));
    coordinator.sweepExpiredRuns();
    assertThat(coordinator.find(runId).orElseThrow().status()).isEqualTo(RunStatus.TIMED_OUT);
    assertThat(coordinator.find(runId).orElseThrow().terminalReason())
        .isEqualTo("DEADLINE_EXCEEDED");
  }

  private static Path temp() {
    try {
      return Files.createTempDirectory("sableos-018-deadline");
    } catch (Exception ex) {
      throw new IllegalStateException(ex);
    }
  }

  @TestConfiguration
  static class ClockConfig {
    @Bean
    @Primary
    Clock testClock() {
      return CLOCK;
    }
  }
}
