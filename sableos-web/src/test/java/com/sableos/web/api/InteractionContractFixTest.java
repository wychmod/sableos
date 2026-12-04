package com.sableos.web.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.sableos.core.interaction.InteractionPolicy;
import com.sableos.core.interaction.InteractionQuestionPayload;
import com.sableos.core.interaction.InteractionService;
import com.sableos.core.interaction.InteractionStatus;
import com.sableos.core.interaction.InteractionType;
import com.sableos.core.interaction.RunInteraction;
import com.sableos.web.api.dto.InteractionRespondRequest;
import com.sableos.web.api.dto.RunInteractionView;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 022：等待期限校验、缺决定返回 400 语义、交互视图对齐契约字段。 */
class InteractionContractFixTest {

  @Test
  @DisplayName("waitTimeoutSeconds 小于 1 拒绝，超过上限裁剪为配置值")
  void waitTimeoutUsesConfiguredLimits() {
    InteractionPolicy policy =
        new InteractionPolicy(
            Set.of("notify"), Set.of("ADMIN"), true, Duration.ofMinutes(2), Duration.ofMinutes(10));

    assertThatThrownBy(() -> InteractionWaitTimeouts.resolve(true, 0, policy))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("waitTimeoutSeconds");
    assertThat(InteractionWaitTimeouts.resolve(true, 30, policy)).isEqualTo(Duration.ofSeconds(30));
    assertThat(InteractionWaitTimeouts.resolve(true, 3600, policy))
        .isEqualTo(Duration.ofMinutes(10));
    assertThat(InteractionWaitTimeouts.resolve(false, 0, policy)).isNull();
    assertThat(InteractionWaitTimeouts.resolve(true, null, policy)).isNull();
  }

  @Test
  @DisplayName("respond 缺少 decision 时抛出可映射为 400 的参数异常")
  void missingDecisionIsBadRequest() {
    InteractionApiController controller =
        new InteractionApiController(mock(InteractionService.class));

    assertThatThrownBy(
            () ->
                controller.respond("req-1", new InteractionRespondRequest(null, null, null, null)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("decision");
    assertThatThrownBy(() -> controller.respond("req-1", null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                controller.respond(
                    "req-1", new InteractionRespondRequest("MAYBE", null, null, null)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("ANSWER");
  }

  @Test
  @DisplayName("交互列表视图使用契约字段名")
  void interactionViewMatchesContract() {
    RunInteraction interaction =
        new RunInteraction(
            "req-1",
            "run-1",
            "web:user-a:assistant",
            "trace",
            InteractionType.QUESTION,
            InteractionStatus.PENDING,
            "user-a",
            Set.of("user-a"),
            Set.of(),
            "call-1",
            "ask_user",
            null,
            null,
            null,
            null,
            null,
            "{\"prompt\":\"选环境\",\"options\":[\"staging\"],\"allowNote\":true,\"noteLabel\":\"补充\"}",
            null,
            null,
            null,
            null,
            com.sableos.core.interaction.ExecutionPhase.NONE,
            com.sableos.core.interaction.ExecutionOutcome.NONE,
            null,
            null,
            0L,
            Instant.parse("2026-12-03T10:30:00Z"),
            Instant.parse("2026-12-03T10:15:00Z"),
            Instant.parse("2026-12-03T10:15:00Z"));

    RunInteractionView view = RunInteractionView.from(interaction);

    assertThat(view.interactionType()).isEqualTo("QUESTION");
    assertThat(view.initiatorPrincipalId()).isEqualTo("user-a");
    assertThat(view.executionToolInvocationId()).isNull();
    assertThat(view.runId()).isEqualTo("run-1");
    InteractionQuestionPayload question = view.question();
    assertThat(question.prompt()).isEqualTo("选环境");
    assertThat(question.options()).containsExactly("staging");
  }
}
