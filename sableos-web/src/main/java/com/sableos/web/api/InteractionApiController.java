package com.sableos.web.api;

import com.sableos.core.interaction.InteractionDecision;
import com.sableos.core.interaction.InteractionDecisionType;
import com.sableos.core.interaction.InteractionRespondResult;
import com.sableos.core.interaction.InteractionService;
import com.sableos.core.interaction.RunInteraction;
import com.sableos.core.security.PrincipalContext;
import com.sableos.web.api.dto.InteractionRespondRequest;
import com.sableos.web.api.dto.InteractionRespondView;
import com.sableos.web.api.dto.RunInteractionView;
import com.sableos.web.common.ApiResponse;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 022：运行交互请求的查询与决定端点。 */
@RestController
@SuppressFBWarnings(
    value = "SPRING_ENDPOINT",
    justification = "两个端点均在服务层调用 AccessAuthorizer：未认证 401、越权 403。")
public class InteractionApiController {

  private final InteractionService interactionService;

  public InteractionApiController(InteractionService interactionService) {
    this.interactionService = interactionService;
  }

  /** 列出运行的全部等待请求（含历史决定），供刷新 / 断线重连后对账。 */
  @GetMapping("/api/v1/runs/{runId}/interactions")
  public ApiResponse<List<RunInteractionView>> list(@PathVariable String runId) {
    return ApiResponse.ok(
        interactionService.listByRunId(runId, PrincipalContext.current()).stream()
            .map(RunInteractionView::from)
            .toList());
  }

  /** 提交答复 / 批准 / 拒绝；重复提交同一决定返回幂等结果。 */
  @PostMapping("/api/v1/interactions/{requestId}/respond")
  public ApiResponse<InteractionRespondView> respond(
      @PathVariable String requestId, @RequestBody InteractionRespondRequest request) {
    if (request == null || request.decision() == null || request.decision().isBlank()) {
      throw new IllegalArgumentException("decision 不能为空");
    }
    InteractionDecisionType type;
    try {
      type =
          InteractionDecisionType.valueOf(
              request.decision().trim().toUpperCase(java.util.Locale.ROOT));
    } catch (IllegalArgumentException ex) {
      throw new IllegalArgumentException("decision 必须是 ANSWER、APPROVE 或 DENY");
    }
    InteractionDecision decision =
        new InteractionDecision(
            type, request.selectedOption(), request.answerText(), request.note());
    InteractionRespondResult result =
        interactionService.respond(requestId, decision, PrincipalContext.current());
    RunInteraction interaction = result.interaction();
    return ApiResponse.ok(
        new InteractionRespondView(
            interaction.requestId(),
            interaction.runId(),
            interaction.status().name(),
            result.idempotentReplay(),
            result.runStatus() == null ? null : result.runStatus().name(),
            result.resumeScheduled(),
            interaction.decidedByPrincipalId(),
            text(interaction.decidedAt())));
  }

  private static String text(java.time.Instant instant) {
    return instant == null ? null : instant.toString();
  }
}
